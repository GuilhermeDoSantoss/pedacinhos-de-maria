package com.pedacinhodemaria.modules.payment.domain;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Cobre a lista de comportamentos críticos exigida na revisão da Fase 1:
 * transição normal, evento duplicado, evento fora de ordem, PAID após
 * EXPIRED/FAILED/CANCELLED, e reviewRequired.
 */
class PaymentApplyEventTest {

    private Payment paymentWithStatus(PaymentStatus status) {
        return Payment.builder()
                .paymentId("p1")
                .orderCode("PM-ABCDE")
                .status(status)
                .events(new ArrayList<>())
                .reviewRequired(false)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
    }

    private PaymentEvent eventOf(String id, PaymentEventType type) {
        return PaymentEvent.builder()
                .providerEventId(id)
                .type(type)
                .occurredAt(Instant.now())
                .receivedAt(Instant.now())
                .build();
    }

    @Test
    void appliedWhenTransitionIsValid() {
        Payment payment = paymentWithStatus(PaymentStatus.PENDING);

        ApplyEventResult result = payment.apply(eventOf("e1", PaymentEventType.PAYMENT_APPROVED));

        assertThat(result).isEqualTo(ApplyEventResult.APPLIED);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PAID);
        assertThat(payment.isReviewRequired()).isFalse();
    }

    @Test
    void createdCanJumpDirectlyToPaid() {
        // Cenário plausível: o provider confirma antes de processarmos o
        // evento de aceitação (PENDING). Tratado como transição direta
        // válida, não como erro.
        Payment payment = paymentWithStatus(PaymentStatus.CREATED);

        ApplyEventResult result = payment.apply(eventOf("e1", PaymentEventType.PAYMENT_APPROVED));

        assertThat(result).isEqualTo(ApplyEventResult.APPLIED);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PAID);
    }

    @Test
    void duplicateEventIsNoOpAndDoesNotChangeStatus() {
        Payment payment = paymentWithStatus(PaymentStatus.PENDING);
        PaymentEvent event = eventOf("e1", PaymentEventType.PAYMENT_APPROVED);
        payment.apply(event);

        ApplyEventResult result = payment.apply(event);

        assertThat(result).isEqualTo(ApplyEventResult.DUPLICATE);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PAID); // não regride nem duplica efeito
    }

    @Test
    void eventAfterPaidIsIgnoredOutOfOrder() {
        Payment payment = paymentWithStatus(PaymentStatus.PAID);

        ApplyEventResult result = payment.apply(eventOf("e2", PaymentEventType.PROVIDER_ACCEPTED));

        assertThat(result).isEqualTo(ApplyEventResult.IGNORED_OUT_OF_ORDER);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PAID); // não regride
    }

    @Test
    void nonPaidEventAfterTerminalStatusIsIgnoredOutOfOrder() {
        Payment payment = paymentWithStatus(PaymentStatus.EXPIRED);

        ApplyEventResult result = payment.apply(eventOf("e3", PaymentEventType.PROVIDER_ACCEPTED));

        assertThat(result).isEqualTo(ApplyEventResult.IGNORED_OUT_OF_ORDER);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.EXPIRED);
    }

    @Test
    void paidAfterExpiredIsAnomalyWithReviewRequired() {
        Payment payment = paymentWithStatus(PaymentStatus.EXPIRED);

        ApplyEventResult result = payment.apply(eventOf("e4", PaymentEventType.PAYMENT_APPROVED));

        assertThat(result).isEqualTo(ApplyEventResult.ANOMALY);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PAID);
        assertThat(payment.isReviewRequired()).isTrue();
    }

    @Test
    void paidAfterFailedIsAnomalyWithReviewRequired() {
        Payment payment = paymentWithStatus(PaymentStatus.FAILED);

        ApplyEventResult result = payment.apply(eventOf("e5", PaymentEventType.PAYMENT_APPROVED));

        assertThat(result).isEqualTo(ApplyEventResult.ANOMALY);
        assertThat(payment.isReviewRequired()).isTrue();
    }

    @Test
    void paidAfterCancelledIsAnomalyWithReviewRequired() {
        Payment payment = paymentWithStatus(PaymentStatus.CANCELLED);

        ApplyEventResult result = payment.apply(eventOf("e6", PaymentEventType.PAYMENT_APPROVED));

        assertThat(result).isEqualTo(ApplyEventResult.ANOMALY);
        assertThat(payment.isReviewRequired()).isTrue();
    }

    @Test
    void eventsAreRecordedEvenWhenIgnoredOrAnomalous() {
        Payment payment = paymentWithStatus(PaymentStatus.EXPIRED);

        payment.apply(eventOf("e7", PaymentEventType.PAYMENT_APPROVED));

        assertThat(payment.getEvents()).hasSize(1);
        assertThat(payment.getEvents().get(0).getProviderEventId()).isEqualTo("e7");
    }
}
