package com.pedacinhodemaria.modules.payment.domain;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Espelha OrderStatusTest — testa exaustivamente a máquina de estados do
 * Payment.
 */
class PaymentStatusTest {

    @ParameterizedTest(name = "{0} pode ir para {1}: {2}")
    @CsvSource({
            "CREATED, PENDING, true",
            "CREATED, FAILED, true",
            "CREATED, CANCELLED, true",
            "CREATED, PAID, false",
            "CREATED, EXPIRED, false",
            "PENDING, PAID, true",
            "PENDING, FAILED, true",
            "PENDING, EXPIRED, true",
            "PENDING, CANCELLED, true",
            "PENDING, CREATED, false",
            "PAID, REFUNDED, true",
            "PAID, PENDING, false",
            "PAID, FAILED, false",
            "FAILED, PENDING, false",
            "FAILED, PAID, false",
            "EXPIRED, PAID, false",
            "CANCELLED, PENDING, false",
            "REFUNDED, PAID, false",
    })
    void validatesAllowedTransitions(PaymentStatus from, PaymentStatus to, boolean expected) {
        assertThat(from.canTransitionTo(to)).isEqualTo(expected);
    }

    @Test
    void terminalStatesHaveNoOutgoingTransitionsExceptPaidToRefunded() {
        assertThat(PaymentStatus.FAILED.allowedNextStates()).isEmpty();
        assertThat(PaymentStatus.EXPIRED.allowedNextStates()).isEmpty();
        assertThat(PaymentStatus.CANCELLED.allowedNextStates()).isEmpty();
        assertThat(PaymentStatus.REFUNDED.allowedNextStates()).isEmpty();
        assertThat(PaymentStatus.PAID.allowedNextStates()).containsExactly(PaymentStatus.REFUNDED);
    }

    @Test
    void onlyCreatedAndPendingAreActive() {
        assertThat(PaymentStatus.activeStates()).containsExactlyInAnyOrder(
                PaymentStatus.CREATED, PaymentStatus.PENDING);
        assertThat(PaymentStatus.CREATED.isActive()).isTrue();
        assertThat(PaymentStatus.PENDING.isActive()).isTrue();
        assertThat(PaymentStatus.PAID.isActive()).isFalse();
    }

    @Test
    void isTerminalReflectsAbsenceOfOutgoingTransitions() {
        assertThat(PaymentStatus.FAILED.isTerminal()).isTrue();
        assertThat(PaymentStatus.EXPIRED.isTerminal()).isTrue();
        assertThat(PaymentStatus.CANCELLED.isTerminal()).isTrue();
        assertThat(PaymentStatus.REFUNDED.isTerminal()).isTrue();
        assertThat(PaymentStatus.PAID.isTerminal()).isFalse(); // ainda pode ir para REFUNDED
        assertThat(PaymentStatus.PENDING.isTerminal()).isFalse();
    }
}
