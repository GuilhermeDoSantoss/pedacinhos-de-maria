package com.pedacinhodemaria.modules.order.service;

import com.mongodb.client.result.UpdateResult;
import com.pedacinhodemaria.modules.order.domain.ReadyNotification;
import com.pedacinhodemaria.modules.order.domain.ReadyNotificationState;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Inspeciona as consultas e atualizações enviadas ao MongoDB. A atomicidade em si é garantida pelo
 * banco (upsert condicional sobre o _id) e só pode ser provada contra um MongoDB real.
 */
@ExtendWith(MockitoExtension.class)
class MongoReadyNotificationStoreTest {

    private static final Instant NOW = Instant.parse("2026-11-06T12:00:00Z");
    private static final Duration LEASE = Duration.ofSeconds(60);

    @Mock private MongoTemplate mongoTemplate;

    private MongoReadyNotificationStore store;

    @BeforeEach
    void setUp() {
        store = new MongoReadyNotificationStore(mongoTemplate);
    }

    private ReadyNotification sending(String claimId) {
        return new ReadyNotification("PM-ABCDE", ReadyNotificationState.SENDING, claimId, NOW, null, null, null, 1, null, null);
    }

    private void givenClaimReturns(ReadyNotification result) {
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(ReadyNotification.class))).thenReturn(result);
    }

    @Test
    void findReadsTheDocumentByOrderCode() {
        ReadyNotification stored = sending("c1");
        when(mongoTemplate.findById("PM-ABCDE", ReadyNotification.class)).thenReturn(stored);

        assertThat(store.find("PM-ABCDE")).containsSame(stored);
        assertThat(store.find("PM-OTHER")).isEmpty();
    }

    @Test
    void anUnconfirmedClaimOnlyMatchesAPreviouslyRejectedRecordOrCreatesTheFirstOne() {
        givenClaimReturns(sending("claim-1"));

        assertThat(store.claim("PM-ABCDE", "claim-1", NOW, LEASE, false, null)).isTrue();

        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        ArgumentCaptor<FindAndModifyOptions> options = ArgumentCaptor.forClass(FindAndModifyOptions.class);
        verify(mongoTemplate).findAndModify(query.capture(), any(Update.class), options.capture(), eq(ReadyNotification.class));
        Document filter = query.getValue().getQueryObject();
        assertThat(filter.get("orderCode")).isEqualTo("PM-ABCDE");
        assertThat(filter.get("state")).isEqualTo(ReadyNotificationState.REJECTED);
        assertThat(filter.containsKey("$or")).isFalse();
        assertThat(options.getValue().isUpsert()).isTrue();
        assertThat(options.getValue().isReturnNew()).isTrue();
    }

    @Test
    void aConfirmedClaimAlsoMatchesAcceptedUnknownAndOnlyExpiredSendingRecords() {
        givenClaimReturns(sending("claim-2"));

        assertThat(store.claim("PM-ABCDE", "claim-2", NOW, LEASE, true, "joao")).isTrue();

        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        verify(mongoTemplate).findAndModify(query.capture(), any(Update.class), any(FindAndModifyOptions.class), eq(ReadyNotification.class));
        Document filter = query.getValue().getQueryObject();
        assertThat(filter.containsKey("state")).isFalse();
        List<?> alternatives = (List<?>) filter.get("$or");
        assertThat(alternatives).hasSize(2);
        String text = alternatives.toString();
        assertThat(text).contains("REJECTED", "ACCEPTED", "UNKNOWN", "SENDING");
        // a reserva em andamento só entra se estiver vencida
        assertThat(alternatives.get(1).toString()).contains("claimedAt").contains("$lt");
    }

    @Test
    @SuppressWarnings("unchecked")
    void theClaimWritesTheReservationAndCountsTheAttempt() {
        givenClaimReturns(sending("claim-3"));

        store.claim("PM-ABCDE", "claim-3", NOW, LEASE, false, null);

        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongoTemplate).findAndModify(any(Query.class), update.capture(), any(FindAndModifyOptions.class), eq(ReadyNotification.class));
        Document written = update.getValue().getUpdateObject();
        Map<String, Object> set = (Map<String, Object>) written.get("$set");
        assertThat(set.get("state")).isEqualTo(ReadyNotificationState.SENDING);
        assertThat(set.get("claimId")).isEqualTo("claim-3");
        assertThat(set.get("claimedAt")).isEqualTo(NOW);
        assertThat(set).doesNotContainKey("resendConfirmedBy");
        assertThat((Map<String, Object>) written.get("$inc")).containsEntry("attempts", 1);
        assertThat(((Map<String, Object>) written.get("$unset")).keySet())
                .contains("finishedAt", "providerMessageId", "failureCode");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aConfirmedClaimRecordsWhoConfirmedAndWhen() {
        givenClaimReturns(sending("claim-4"));

        store.claim("PM-ABCDE", "claim-4", NOW, LEASE, true, "joao");

        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongoTemplate).findAndModify(any(Query.class), update.capture(), any(FindAndModifyOptions.class), eq(ReadyNotification.class));
        Map<String, Object> set = (Map<String, Object>) update.getValue().getUpdateObject().get("$set");
        assertThat(set.get("resendConfirmedBy")).isEqualTo("joao");
        assertThat(set.get("resendConfirmedAt")).isEqualTo(NOW);
    }

    @Test
    void aDuplicateKeyMeansAnotherRequestHoldsTheRecordSoTheClaimIsNotObtained() {
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(ReadyNotification.class))).thenThrow(new DuplicateKeyException("E11000"));

        assertThat(store.claim("PM-ABCDE", "claim-5", NOW, LEASE, false, null)).isFalse();
    }

    @Test
    void aClaimIsOnlyObtainedWhenTheReturnedRecordCarriesThisClaimId() {
        givenClaimReturns(sending("someone-else"));

        assertThat(store.claim("PM-ABCDE", "claim-6", NOW, LEASE, false, null)).isFalse();
    }

    @Test
    @SuppressWarnings("unchecked")
    void finishOnlyUpdatesTheSendingRecordOfTheSameClaim() {
        when(mongoTemplate.updateFirst(any(Query.class), any(Update.class), eq(ReadyNotification.class)))
                .thenReturn(UpdateResult.acknowledged(1L, 1L, null));

        boolean stored = store.finish("PM-ABCDE", "claim-7", ReadyNotificationState.ACCEPTED, "wamid.1", null, NOW);

        assertThat(stored).isTrue();
        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongoTemplate).updateFirst(query.capture(), update.capture(), eq(ReadyNotification.class));
        Document filter = query.getValue().getQueryObject();
        assertThat(filter.get("orderCode")).isEqualTo("PM-ABCDE");
        assertThat(filter.get("claimId")).isEqualTo("claim-7");
        assertThat(filter.get("state")).isEqualTo(ReadyNotificationState.SENDING);
        Map<String, Object> set = (Map<String, Object>) update.getValue().getUpdateObject().get("$set");
        assertThat(set.get("state")).isEqualTo(ReadyNotificationState.ACCEPTED);
        assertThat(set.get("providerMessageId")).isEqualTo("wamid.1");
        assertThat(set.get("finishedAt")).isEqualTo(NOW);
        assertThat(set).doesNotContainKey("failureCode");
    }

    @Test
    void finishReportsFalseWhenNoRecordMatchedTheClaim() {
        when(mongoTemplate.updateFirst(any(Query.class), any(Update.class), eq(ReadyNotification.class)))
                .thenReturn(UpdateResult.acknowledged(0L, 0L, null));

        assertThat(store.finish("PM-ABCDE", "stale", ReadyNotificationState.REJECTED, null, "190", NOW)).isFalse();
    }

    @Test
    void finishReportsFalseWhenTheDriverReturnsNothing() {
        assertThat(store.finish("PM-ABCDE", "c", ReadyNotificationState.UNKNOWN, null, "TIMEOUT", NOW)).isFalse();
    }

    @Test
    @SuppressWarnings("unchecked")
    void aNewClaimClearsTheDeliveryTrackingOfThePreviousAttemptSoItsLateEventsCannotBeInherited() {
        givenClaimReturns(sending("claim-6"));

        store.claim("PM-ABCDE", "claim-6", NOW, LEASE, true, "ana");

        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongoTemplate).findAndModify(any(Query.class), update.capture(), any(FindAndModifyOptions.class), eq(ReadyNotification.class));
        assertThat(((Map<String, Object>) update.getValue().getUpdateObject().get("$unset")).keySet())
                .contains("deliveryStatus", "deliveryRank", "deliveryEventAt", "deliveryUpdatedAt", "deliveryErrorCode");
    }
}
