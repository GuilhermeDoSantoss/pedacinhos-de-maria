package com.pedacinhodemaria.modules.payment.gateway;

import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;

class ChargeCreationReadinessTest {

    @Test
    void theSimulatedGatewayIsReady() {
        FakePaymentGateway gateway = new FakePaymentGateway();
        assertThat(gateway.canCreateCharges()).isTrue();
        assertThat(gateway.unavailableReason()).isNull();
    }

    @Test
    void theMercadoPagoGatewayIsNotReadyWhileThePayerEmailRequirementIsNotMet() {
        MercadoPagoPaymentGateway gateway =
                new MercadoPagoPaymentGateway(RestClient.builder(), "https://api.mercadopago.com", "token");
        assertThat(gateway.canCreateCharges()).isFalse();
        assertThat(gateway.unavailableReason()).contains("payer.email");
    }
}
