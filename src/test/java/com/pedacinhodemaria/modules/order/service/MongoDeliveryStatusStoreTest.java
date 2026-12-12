package com.pedacinhodemaria.modules.order.service;

import com.mongodb.client.result.UpdateResult;
import com.pedacinhodemaria.modules.order.domain.ReadyNotification;
import com.pedacinhodemaria.modules.order.domain.ReadyNotificationState;
import com.pedacinhodemaria.modules.order.domain.WhatsAppDeliveryStatus;
import com.pedacinhodemaria.modules.order.service.DeliveryStatusStore.Result;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Inspeciona a atualização condicional enviada ao MongoDB e a classificação quando ela não se aplica. A regra em si
 * (mesmo id de mensagem, rank maior, atômica) só se prova contra um MongoDB real: WhatsAppWebhookMongoIntegrationTest.
 */
@ExtendWith(MockitoExtension.class)
class MongoDeliveryStatusStoreTest {

    private static final Instant NOW = Instant.parse("2026-11-09T12:00:00Z");
    private static final Instant EVENT = Instant.parse("2026-11-09T11:59:58Z");
    private static final Duration WINDOW = Duration.ofSeconds(120);

    @Mock private MongoTemplate mongoTemplate;

    private MongoDeliveryStatusStore store;

    @BeforeEach
    void setUp() {
        store = new MongoDeliveryStatusStore(mongoTemplate);
    }

    private void givenUpdateMatches(long... matched) {
        var stubbing = when(mongoTemplate.updateFirst(any(Query.class), any(Update.class), eq(ReadyNotification.class)));
        UpdateResult first = UpdateResult.acknowledged(matched[0], matched[0], null);
        if (matched.length == 1) {
            stubbing.thenReturn(first);
        } else {
            stubbing.thenReturn(first, UpdateResult.acknowledged(matched[1], matched[1], null));
        }
    }

    private static ReadyNotification existing(ReadyNotificationState state, String messageId, Instant claimedAt, Integer rank) {
        return new ReadyNotification("PM-ABCDE", state, "claim", claimedAt, null, messageId, null, 1, null, null,
                rank == null ? null : WhatsAppDeliveryStatus.SENT, rank, null, null, null);
    }

    private Result apply(WhatsAppDeliveryStatus status, Instant eventAt, String errorCode) {
        return store.apply("PM-ABCDE", "wamid.A1", status, eventAt, errorCode, NOW, WINDOW);
    }

    @SuppressWarnings("unchecked")
    @Test
    void theUpdateOnlyMatchesTheSameOrderTheSameMessageIdAndALowerRank() {
        givenUpdateMatches(1);

        assertThat(apply(WhatsAppDeliveryStatus.DELIVERED, EVENT, null)).isEqualTo(Result.APPLIED);

        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongoTemplate).updateFirst(query.capture(), update.capture(), eq(ReadyNotification.class));
        Document filter = query.getValue().getQueryObject();
        assertThat(filter.get("orderCode")).isEqualTo("PM-ABCDE");
        assertThat(filter.get("providerMessageId")).as("só a tentativa dona deste id").isEqualTo("wamid.A1");
        List<Document> alternatives = (List<Document>) filter.get("$or");
        assertThat(alternatives).hasSize(2);
        assertThat(alternatives.get(0).get("deliveryRank")).isEqualTo(new Document("$exists", false));
        assertThat(alternatives.get(1).get("deliveryRank")).isEqualTo(new Document("$lt", 3));
        Map<String, Object> set = (Map<String, Object>) update.getValue().getUpdateObject().get("$set");
        assertThat(set).containsEntry("deliveryStatus", WhatsAppDeliveryStatus.DELIVERED).containsEntry("deliveryRank", 3)
                .containsEntry("deliveryEventAt", EVENT).containsEntry("deliveryUpdatedAt", NOW);
    }

    @SuppressWarnings("unchecked")
    @Test
    void aFailureRecordsItsErrorCodeAndAnyOtherStatusClearsTheOldOne() {
        givenUpdateMatches(1);

        apply(WhatsAppDeliveryStatus.FAILED, EVENT, "131026");
        apply(WhatsAppDeliveryStatus.DELIVERED, EVENT, null);

        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongoTemplate, times(2)).updateFirst(any(Query.class), update.capture(), eq(ReadyNotification.class));
        Document failed = update.getAllValues().get(0).getUpdateObject();
        assertThat((Map<String, Object>) failed.get("$set")).containsEntry("deliveryErrorCode", "131026");
        Document delivered = update.getAllValues().get(1).getUpdateObject();
        assertThat(((Map<String, Object>) delivered.get("$unset")).keySet()).containsExactly("deliveryErrorCode");
    }

    @SuppressWarnings("unchecked")
    @Test
    void aMissingProviderTimestampFallsBackToTheReceiptTime() {
        givenUpdateMatches(1);

        apply(WhatsAppDeliveryStatus.SENT, null, null);

        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongoTemplate).updateFirst(any(Query.class), update.capture(), eq(ReadyNotification.class));
        assertThat((Map<String, Object>) update.getValue().getUpdateObject().get("$set")).containsEntry("deliveryEventAt", NOW);
    }

    @Test
    void anUnknownOrderMeansUnknownMessage() {
        givenUpdateMatches(0);

        assertThat(apply(WhatsAppDeliveryStatus.SENT, EVENT, null)).isEqualTo(Result.UNKNOWN_MESSAGE);
    }

    @Test
    void aKnownMessageWithEqualOrHigherRankIsADuplicateOrStaleEvent() {
        givenUpdateMatches(0);
        when(mongoTemplate.findById("PM-ABCDE", ReadyNotification.class))
                .thenReturn(existing(ReadyNotificationState.ACCEPTED, "wamid.A1", NOW.minusSeconds(30), 4));

        assertThat(apply(WhatsAppDeliveryStatus.DELIVERED, EVENT, null)).isEqualTo(Result.DUPLICATE_OR_STALE);
        assertThat(apply(WhatsAppDeliveryStatus.READ, EVENT, null)).as("igual").isEqualTo(Result.DUPLICATE_OR_STALE);
    }

    @Test
    void ifTheMessageIdWasRecordedBetweenTheUpdateAndTheReadTheEventIsAppliedAgain() {
        givenUpdateMatches(0, 1);
        when(mongoTemplate.findById("PM-ABCDE", ReadyNotification.class))
                .thenReturn(existing(ReadyNotificationState.ACCEPTED, "wamid.A1", NOW.minusSeconds(1), null));

        assertThat(apply(WhatsAppDeliveryStatus.SENT, EVENT, null)).isEqualTo(Result.APPLIED);

        verify(mongoTemplate, times(2)).updateFirst(any(Query.class), any(Update.class), eq(ReadyNotification.class));
    }

    @Test
    void twoRacesInARowAreLeftToTheProviderToRedeliver() {
        givenUpdateMatches(0);
        when(mongoTemplate.findById("PM-ABCDE", ReadyNotification.class))
                .thenReturn(existing(ReadyNotificationState.ACCEPTED, "wamid.A1", NOW.minusSeconds(1), 1));

        assertThat(apply(WhatsAppDeliveryStatus.DELIVERED, EVENT, null)).isEqualTo(Result.PENDING_ATTEMPT);
    }

    @Test
    void anAttemptStillBeingRecordedIsPendingButOnlyForTheConfiguredWindow() {
        givenUpdateMatches(0);
        when(mongoTemplate.findById("PM-ABCDE", ReadyNotification.class))
                .thenReturn(existing(ReadyNotificationState.SENDING, null, NOW.minusSeconds(10), null))
                .thenReturn(existing(ReadyNotificationState.SENDING, null, NOW.minusSeconds(300), null));

        assertThat(apply(WhatsAppDeliveryStatus.SENT, EVENT, null)).isEqualTo(Result.PENDING_ATTEMPT);
        assertThat(apply(WhatsAppDeliveryStatus.SENT, EVENT, null)).as("reserva abandonada: não há o que esperar").isEqualTo(Result.UNKNOWN_MESSAGE);
    }

    @Test
    void aMessageIdThatBelongsToAnotherAttemptIsUnknownNeverApplied() {
        givenUpdateMatches(0);
        when(mongoTemplate.findById("PM-ABCDE", ReadyNotification.class))
                .thenReturn(existing(ReadyNotificationState.ACCEPTED, "wamid.A2", NOW.minusSeconds(5), null));

        assertThat(apply(WhatsAppDeliveryStatus.DELIVERED, EVENT, null)).isEqualTo(Result.UNKNOWN_MESSAGE);
    }
}
