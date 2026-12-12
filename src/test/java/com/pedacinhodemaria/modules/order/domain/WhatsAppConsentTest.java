package com.pedacinhodemaria.modules.order.domain;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class WhatsAppConsentTest {

    private static final Instant NOW = Instant.parse("2026-11-09T12:00:00Z");

    @Test
    void anExplicitYesWithAKnownTextVersionOnATakeawayOrderWithPhoneIsRecordedWithServerEvidence() {
        WhatsAppConsent consent = WhatsAppConsent.evaluate(true, "v1", OrderType.TAKEAWAY, true, NOW);

        assertThat(consent).isNotNull();
        assertThat(consent.getGrantedAt()).isEqualTo(NOW);
        assertThat(consent.getSource()).isEqualTo(WhatsAppConsent.SOURCE_CUSTOMER_APP);
        assertThat(consent.getTextVersion()).isEqualTo("v1");
    }

    @Test
    void anythingOtherThanAnExplicitYesIsNotConsent() {
        assertThat(WhatsAppConsent.evaluate(false, "v1", OrderType.TAKEAWAY, true, NOW)).as("checkbox desmarcado").isNull();
        assertThat(WhatsAppConsent.evaluate(null, "v1", OrderType.TAKEAWAY, true, NOW)).as("campo ausente ou valor inválido").isNull();
    }

    @Test
    void anUnknownOrMissingTextVersionMeansTheServerDoesNotKnowWhatTheCustomerSaw() {
        for (String version : new String[]{null, "", "v2", "V1", "v1 ", "<script>", "x".repeat(100)}) {
            assertThat(WhatsAppConsent.evaluate(true, version, OrderType.TAKEAWAY, true, NOW)).as("versão: " + version).isNull();
        }
    }

    @Test
    void consentOnlyExistsForATakeawayOrderThatHasAPhone() {
        assertThat(WhatsAppConsent.evaluate(true, "v1", OrderType.DINE_IN, true, NOW)).isNull();
        assertThat(WhatsAppConsent.evaluate(true, "v1", OrderType.TAKEAWAY, false, NOW)).isNull();
        assertThat(WhatsAppConsent.evaluate(true, "v1", null, true, NOW)).isNull();
    }

    @Test
    void evidenceCreatedByEvaluateIsAlwaysIntactForATakeawayOrder() {
        WhatsAppConsent consent = WhatsAppConsent.evaluate(true, "v1", OrderType.TAKEAWAY, true, NOW);

        assertThat(consent.isValidEvidenceFor(OrderType.TAKEAWAY)).isTrue();
        assertThat(consent.isValidEvidenceFor(OrderType.DINE_IN)).isFalse();
        assertThat(consent.isValidEvidenceFor(null)).isFalse();
    }

    @Test
    void oldIncompleteOrInconsistentRecordsAreNotEvidence() {
        assertThat(new WhatsAppConsent(null, "CUSTOMER_APP", "v1").isValidEvidenceFor(OrderType.TAKEAWAY)).isFalse();
        assertThat(new WhatsAppConsent(NOW, null, "v1").isValidEvidenceFor(OrderType.TAKEAWAY)).isFalse();
        assertThat(new WhatsAppConsent(NOW, "customer_app", "v1").isValidEvidenceFor(OrderType.TAKEAWAY)).isFalse();
        assertThat(new WhatsAppConsent(NOW, "STAFF", "v1").isValidEvidenceFor(OrderType.TAKEAWAY)).isFalse();
        assertThat(new WhatsAppConsent(NOW, "CUSTOMER_APP", null).isValidEvidenceFor(OrderType.TAKEAWAY)).isFalse();
        assertThat(new WhatsAppConsent(NOW, "CUSTOMER_APP", "v9").isValidEvidenceFor(OrderType.TAKEAWAY)).isFalse();
    }
}
