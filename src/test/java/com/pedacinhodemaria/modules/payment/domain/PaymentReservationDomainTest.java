package com.pedacinhodemaria.modules.payment.domain;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PaymentReservationDomainTest {

    private static final Instant NOW = Instant.parse("2026-10-31T12:00:00Z");

    private Payment reservation() {
        return Payment.reserve("p1", "PM-ONL01", new BigDecimal("30.90"), "SANDBOX", NOW);
    }

    private Payment pendingWithCharge(String chargeId) {
        return reservation().toBuilder().status(PaymentStatus.PENDING).providerTransactionId(chargeId).build();
    }

    private PaymentEvent event(String id, PaymentEventType type) {
        return PaymentEvent.builder().providerEventId(id).type(type).occurredAt(NOW).receivedAt(NOW).build();
    }

    @Test
    void aReservationIsBornCreatedWithTheFrozenAmountAndNoChargeYet() {
        Payment payment = reservation();

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.CREATED);
        assertThat(payment.isActive()).isTrue();
        assertThat(payment.isReservationUnresolved()).isTrue();
        assertThat(payment.getAmount()).isEqualByComparingTo("30.90");
        assertThat(payment.getCreatedAt()).isEqualTo(NOW);
        assertThat(payment.getReadyAt()).isNull();
        assertThat(payment.getCreationAttempts()).isZero();
        assertThat(payment.getOrphanCharges()).isEmpty();
        assertThat(payment.blocksNewAttempt()).isFalse();
    }

    @Test
    void onlyACreatedPaymentWithoutAChargeIdIsAnUnresolvedReservation() {
        assertThat(pendingWithCharge("ORD-1").isReservationUnresolved()).isFalse();
        assertThat(reservation().toBuilder().providerTransactionId("ORD-1").build().isReservationUnresolved()).isFalse();
        assertThat(reservation().toBuilder().providerTransactionId(" ").build().isReservationUnresolved()).isTrue();
        assertThat(reservation().toBuilder().status(PaymentStatus.CANCELLED).build().isReservationUnresolved()).isFalse();
    }

    @Test
    void applyingAnEventBumpsTheRevisionButADuplicateDoesNot() {
        Payment payment = pendingWithCharge("ORD-1");
        long before = payment.getRevision();

        assertThat(payment.apply(event("ORD-1:PAYMENT_APPROVED", PaymentEventType.PAYMENT_APPROVED))).isEqualTo(ApplyEventResult.APPLIED);
        long afterFirst = payment.getRevision();
        assertThat(payment.apply(event("ORD-1:PAYMENT_APPROVED", PaymentEventType.PAYMENT_APPROVED))).isEqualTo(ApplyEventResult.DUPLICATE);

        assertThat(afterFirst).isGreaterThan(before);
        assertThat(payment.getRevision()).isEqualTo(afterFirst);
    }

    @Test
    void anExtraChargeIsRegisteredOnceAndBlocksNewAttemptsUntilTheProviderConfirmsItEnded() {
        Payment payment = pendingWithCharge("X");

        assertThat(payment.addOrphanCandidate("Y", NOW)).isTrue();
        assertThat(payment.addOrphanCandidate("Y", NOW)).isFalse();
        assertThat(payment.hasUnresolvedOrphans()).isTrue();
        assertThat(payment.blocksNewAttempt()).isTrue();

        payment.recordOrphanState("Y", PaymentEventType.PROVIDER_ACCEPTED, NOW);
        assertThat(payment.hasUnresolvedOrphans()).isTrue();
        payment.recordOrphanState("Y", PaymentEventType.PAYMENT_APPROVED, NOW);
        assertThat(payment.hasUnresolvedOrphans()).isTrue();
        payment.recordOrphanState("Y", PaymentEventType.PAYMENT_CANCELLED, NOW);
        assertThat(payment.hasUnresolvedOrphans()).isFalse();
        assertThat(payment.blocksNewAttempt()).isFalse();
    }

    @Test
    void theMainChargeIsNeverAnExtraChargeEvenIfItWasRegisteredBeforeTheMainWasKnown() {
        Payment payment = reservation();
        payment.addOrphanCandidate("X", NOW);
        Payment concluded = payment.toBuilder().status(PaymentStatus.PENDING).providerTransactionId("X").build();

        assertThat(concluded.pendingOrphans()).isEmpty();
        assertThat(pendingWithCharge("X").addOrphanCandidate("X", NOW)).isFalse();
    }

    @Test
    void theFirstInterventionReasonIsNeverOverwritten() {
        Payment payment = pendingWithCharge("X");

        payment.flagIntervention(InterventionReason.ORPHAN_CHARGE_APPROVED, NOW);
        payment.flagIntervention(InterventionReason.ORPHAN_CHARGE_CANCEL_UNCONFIRMED, NOW);

        assertThat(payment.getInterventionReason()).isEqualTo(InterventionReason.ORPHAN_CHARGE_APPROVED);
        assertThat(payment.blocksNewAttempt()).isTrue();
    }

    @Test
    void anAmbiguousReservationCanBeClosedOnlyWithEvidenceAndWhenNoOneIsCreatingIt() {
        Payment payment = reservation();

        payment.closeAmbiguousReservation("protocolo-1", NOW);

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.CANCELLED);
        assertThat(payment.isActive()).isFalse();
        assertThat(payment.getEvents()).hasSize(1);
        assertThat(payment.getEvents().get(0).getProviderEventId()).isEqualTo("manual-closure:protocolo-1");
    }

    @Test
    void closingWithoutEvidenceOrWhileALeaseIsLiveOrAfterAChargeIsKnownIsRefused() {
        assertThatThrownBy(() -> reservation().closeAmbiguousReservation(" ", NOW)).isInstanceOf(IllegalArgumentException.class);
        Payment leased = reservation().toBuilder().creationClaimToken("t").creationClaimUntil(NOW.plusSeconds(30)).build();
        assertThatThrownBy(() -> leased.closeAmbiguousReservation("protocolo-1", NOW)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> pendingWithCharge("X").closeAmbiguousReservation("protocolo-1", NOW))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void moreThanOneCreationAttemptOrAnUnaccountedExecutionNeedsHumanReviewUntilAcknowledged() {
        Payment once = reservation().toBuilder().creationAttempts(1).build();
        Payment twice = reservation().toBuilder().creationAttempts(2).build();
        Payment unaccounted = reservation().toBuilder().executionUnaccounted(true).build();

        assertThat(once.needsHumanReview()).isFalse();
        assertThat(twice.needsHumanReview()).isTrue();
        assertThat(unaccounted.needsHumanReview()).isTrue();
        assertThat(twice.blocksNewAttempt()).isTrue();

        twice.acknowledgeReview("revisao-1", NOW);

        assertThat(twice.needsHumanReview()).isFalse();
        assertThat(twice.blocksNewAttempt()).isFalse();
        assertThat(twice.getHumanReviewEvidence()).isEqualTo("revisao-1");
    }

    @Test
    void acknowledgingClearsTheInterventionButNeverFabricatesTheStateOfAnOpenExtraCharge() {
        Payment payment = pendingWithCharge("X");
        payment.addOrphanCandidate("Y", NOW);
        payment.flagIntervention(InterventionReason.ORPHAN_CHARGE_APPROVED, NOW);

        payment.acknowledgeReview("revisao-1", NOW);

        assertThat(payment.getInterventionReason()).isNull();
        assertThat(payment.hasUnresolvedOrphans()).isTrue();
        assertThat(payment.blocksNewAttempt()).isTrue();
        assertThatThrownBy(() -> payment.acknowledgeReview(" ", NOW)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void closingAReservationThatStillHoldsAClaimMarksTheExecutionAsUnaccounted() {
        Payment leased = reservation().toBuilder().creationClaimToken("t").creationClaimUntil(NOW.minusSeconds(1)).build();

        leased.closeAmbiguousReservation("protocolo-1", NOW);

        assertThat(leased.isExecutionUnaccounted()).isTrue();
        assertThat(leased.getCreationClaimToken()).isNull();
        assertThat(reservation().toBuilder().build().isExecutionUnaccounted()).isFalse();
    }
}
