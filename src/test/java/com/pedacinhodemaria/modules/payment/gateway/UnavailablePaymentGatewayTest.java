package com.pedacinhodemaria.modules.payment.gateway;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UnavailablePaymentGatewayTest {

    private final UnavailablePaymentGateway gateway = new UnavailablePaymentGateway();

    @Test
    void everyProviderOperationFailsAsUnavailable() {
        assertThatThrownBy(() -> gateway.createPayment(new PaymentGatewayRequest("p1", BigDecimal.TEN)))
                .isInstanceOf(PaymentGatewayUnavailableException.class);
        assertThatThrownBy(() -> gateway.fetchPayment("ORD1")).isInstanceOf(PaymentGatewayUnavailableException.class);
        assertThatThrownBy(() -> gateway.cancelPayment("ORD1")).isInstanceOf(PaymentGatewayUnavailableException.class);
    }

    @Test
    void itNeverDeclaresTheCapacityToCreateCharges() {
        assertThat(gateway.canCreateCharges()).isFalse();
        assertThat(gateway.unavailableReason()).isNotBlank();
        assertThat(gateway.providerName()).isEqualTo("NONE");
    }
}
