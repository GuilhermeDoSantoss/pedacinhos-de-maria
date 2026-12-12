package com.pedacinhodemaria.modules.order.domain;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static com.pedacinhodemaria.modules.order.domain.OrderStatus.PENDING_PAYMENT;
import static org.assertj.core.api.Assertions.assertThat;

class OrderStatusPendingPaymentTest {

    @ParameterizedTest(name = "{0} pode ir para {1}: {2}")
    @CsvSource({
            "PENDING_PAYMENT, RECEIVED, true",
            "PENDING_PAYMENT, CANCELLED, true",
            "PENDING_PAYMENT, PREPARING, false",
            "PENDING_PAYMENT, READY, false",
            "PENDING_PAYMENT, DELIVERED, false",
            "RECEIVED, PENDING_PAYMENT, false",
            "PREPARING, PENDING_PAYMENT, false",
    })
    void validatesTransitionsInvolvingPendingPayment(OrderStatus from, OrderStatus to, boolean expected) {
        assertThat(from.canTransitionTo(to)).isEqualTo(expected);
    }

    @Test
    void pendingPaymentIsNeverShownToTheKitchenNorTrackedByTheTimer() {
        assertThat(OrderStatus.kitchenBoardStates()).doesNotContain(PENDING_PAYMENT);
        assertThat(OrderStatus.activeStates()).doesNotContain(PENDING_PAYMENT);
    }
}