package com.pedacinhodemaria.modules.order.service;

import com.pedacinhodemaria.modules.order.domain.WhatsAppOptOutSource;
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

import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MongoWhatsAppOptOutStoreTest {

    private static final Instant AT = Instant.parse("2026-11-09T12:00:00Z");

    @Mock private MongoTemplate mongoTemplate;

    private MongoWhatsAppOptOutStore store;

    @BeforeEach
    void setUp() {
        store = new MongoWhatsAppOptOutStore(mongoTemplate);
    }

    @Test
    void isOptedOutLooksTheNumberUpByItsKeyInTheDedicatedCollection() {
        when(mongoTemplate.exists(any(Query.class), eq("whatsapp_opt_outs"))).thenReturn(true);

        assertThat(store.isOptedOut("2199998888")).isTrue();

        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        verify(mongoTemplate).exists(query.capture(), eq("whatsapp_opt_outs"));
        assertThat(query.getValue().getQueryObject().get("_id")).isEqualTo("2199998888");
    }

    @Test
    void aNumberNotInTheRegistryIsNotOptedOut() {
        assertThat(store.isOptedOut("2199998888")).isFalse();
    }

    @SuppressWarnings("unchecked")
    @Test
    void optOutIsAnAtomicUpsertThatKeepsTheFirstEvidence() {
        store.optOut("2199998888", AT, WhatsAppOptOutSource.STAFF, "ana@restaurante.com", "PM-ABCDE");

        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongoTemplate).upsert(query.capture(), update.capture(), eq("whatsapp_opt_outs"));
        assertThat(query.getValue().getQueryObject().get("_id")).isEqualTo("2199998888");
        Document written = update.getValue().getUpdateObject();
        assertThat(written.keySet()).as("só $setOnInsert: um segundo pedido não sobrescreve a evidência").containsExactly("$setOnInsert");
        Map<String, Object> fields = (Map<String, Object>) written.get("$setOnInsert");
        assertThat(fields).containsEntry("revokedAt", AT).containsEntry("source", "STAFF")
                .containsEntry("recordedBy", "ana@restaurante.com").containsEntry("orderCode", "PM-ABCDE");
    }

    @Test
    void aConcurrentDuplicateOfTheSameRevocationIsIdempotentNotAnError() {
        when(mongoTemplate.upsert(any(Query.class), any(Update.class), eq("whatsapp_opt_outs")))
                .thenThrow(new org.springframework.dao.DuplicateKeyException("E11000"));

        store.optOut("2199998888", AT, WhatsAppOptOutSource.CUSTOMER_REPLY, null, null);

        verify(mongoTemplate).upsert(any(Query.class), any(Update.class), eq("whatsapp_opt_outs"));
    }

    @SuppressWarnings("unchecked")
    @Test
    void aRevocationRequestedByTheCustomerOnWhatsAppStoresNoStaffOrOrderData() {
        store.optOut("2199998888", AT, WhatsAppOptOutSource.CUSTOMER_REPLY, null, null);

        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongoTemplate).upsert(any(Query.class), update.capture(), eq("whatsapp_opt_outs"));
        Map<String, Object> fields = (Map<String, Object>) update.getValue().getUpdateObject().get("$setOnInsert");
        assertThat(fields).containsEntry("source", "CUSTOMER_REPLY").doesNotContainKeys("recordedBy", "orderCode");
    }
}
