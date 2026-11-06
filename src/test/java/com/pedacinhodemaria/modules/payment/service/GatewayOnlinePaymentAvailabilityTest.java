package com.pedacinhodemaria.modules.payment.service;

import com.pedacinhodemaria.config.PaymentProviderSelection;
import com.pedacinhodemaria.modules.payment.gateway.ChargeCreationReadiness;
import com.pedacinhodemaria.modules.payment.gateway.FakePaymentGateway;
import com.pedacinhodemaria.modules.payment.gateway.MercadoPagoPaymentGateway;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGateway;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayRequest;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayResponse;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayStatus;
import com.pedacinhodemaria.modules.payment.gateway.UnavailablePaymentGateway;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.web.client.RestClient;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class GatewayOnlinePaymentAvailabilityTest {

    private static final PaymentProviderSelection NO_PROVIDER =
            new PaymentProviderSelection(new MockEnvironment(), "", false);

    private static GatewayOnlinePaymentAvailability availabilityOf(PaymentGateway gateway) {
        return new GatewayOnlinePaymentAvailability(gateway, NO_PROVIDER);
    }

    @Test
    void theGatewayThatDeclaresNoProviderIsUnavailable() {
        assertThat(availabilityOf(new UnavailablePaymentGateway()).isAvailable()).isFalse();
    }

    @Test
    void theSimulatedGatewayIsAvailable() {
        assertThat(availabilityOf(new FakePaymentGateway()).isAvailable()).isTrue();
    }

    @Test
    void theMercadoPagoGatewayIsUnavailableBecausePayerIdentificationIsMissing() {
        MercadoPagoPaymentGateway gateway =
                new MercadoPagoPaymentGateway(RestClient.builder(), "https://api.mercadopago.com", "token");
        assertThat(availabilityOf(gateway).isAvailable()).isFalse();
    }

    @Test
    void aGatewayThatDoesNotDeclareReadinessIsTreatedAsUnavailable() {
        assertThat(availabilityOf(mock(PaymentGateway.class)).isAvailable()).isFalse();
    }

    @Test
    void availabilityFollowsTheReadinessOfTheGatewayAtEveryCall() {
        AtomicBoolean ready = new AtomicBoolean(true);
        GatewayOnlinePaymentAvailability availability = availabilityOf(new SwitchableGateway(ready));
        assertThat(availability.isAvailable()).isTrue();
        ready.set(false);
        assertThat(availability.isAvailable()).isFalse();
    }

    private record SwitchableGateway(AtomicBoolean ready) implements PaymentGateway, ChargeCreationReadiness {
        @Override public PaymentGatewayResponse createPayment(PaymentGatewayRequest request) { return null; }
        @Override public PaymentGatewayStatus fetchPayment(String providerTransactionId) { return null; }
        @Override public PaymentGatewayStatus cancelPayment(String providerTransactionId) { return null; }
        @Override public String providerName() { return "TEST"; }
        @Override public boolean canCreateCharges() { return ready.get(); }
        @Override public String unavailableReason() { return ready.get() ? null : "desligado"; }
    }
}
