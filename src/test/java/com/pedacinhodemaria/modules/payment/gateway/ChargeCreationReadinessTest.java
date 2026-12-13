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
    void theOpenPixGatewayIsReadyOnlyWithCredentialAndHttpsAddress() {
        assertThat(new OpenPixPaymentGateway(RestClient.builder(), "https://api.woovi-sandbox.com", "app-id-ficticio")
                .canCreateCharges()).isTrue();
        assertThat(new OpenPixPaymentGateway(RestClient.builder(), "https://api.woovi-sandbox.com", " ")
                .canCreateCharges()).isFalse();
        assertThat(new OpenPixPaymentGateway(RestClient.builder(), "http://api.woovi-sandbox.com", "app-id-ficticio")
                .canCreateCharges()).isFalse();
    }

    @Test
    void theUnavailableGatewayIsNeverReady() {
        UnavailablePaymentGateway gateway = new UnavailablePaymentGateway();

        assertThat(gateway.canCreateCharges()).isFalse();
        assertThat(gateway.unavailableReason()).isNotBlank();
    }
}
