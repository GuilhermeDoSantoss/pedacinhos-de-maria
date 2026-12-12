package com.pedacinhodemaria.modules.payment.domain;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * O prazo do cliente é uma pergunta de domínio: terminou quando agora >= expiresAt. Responder a ela nunca muda
 * o estado financeiro nem registra evento.
 */
class PaymentDeadlineTest {

    private static final Instant DEADLINE = Instant.parse("2026-10-29T12:05:00Z");

    private Payment pendingUntil(Instant expiresAt) {
        return Payment.builder().paymentId("p1").orderCode("PM-DEAD1").status(PaymentStatus.PENDING)
                .expiresAt(expiresAt).build();
    }

    @Test
    void aPaymentWithoutADeadlineIsNeverPastIt() {
        assertThat(pendingUntil(null).isPastDeadline(Instant.parse("2030-01-01T00:00:00Z"))).isFalse();
    }

    @Test
    void beforeTheDeadlineThePaymentIsNotPastIt() {
        assertThat(pendingUntil(DEADLINE).isPastDeadline(DEADLINE.minusSeconds(1))).isFalse();
    }

    @Test
    void exactlyAtTheDeadlineThePaymentIsPastIt() {
        assertThat(pendingUntil(DEADLINE).isPastDeadline(DEADLINE)).isTrue();
    }

    @Test
    void oneNanosecondBeforeTheDeadlineThePaymentIsNotPastIt() {
        assertThat(pendingUntil(DEADLINE).isPastDeadline(DEADLINE.minusNanos(1))).isFalse();
    }

    @Test
    void afterTheDeadlineThePaymentIsPastIt() {
        assertThat(pendingUntil(DEADLINE).isPastDeadline(DEADLINE.plusSeconds(1))).isTrue();
    }

    @Test
    void askingAboutTheDeadlineNeverChangesTheStatusNorRecordsEvents() {
        Payment payment = pendingUntil(DEADLINE);

        payment.isPastDeadline(DEADLINE.plusSeconds(3600));

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(payment.getEvents()).isEmpty();
    }
}