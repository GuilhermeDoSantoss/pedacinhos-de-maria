package com.pedacinhodemaria.modules.payment.service;

import com.pedacinhodemaria.config.PaymentProviderSelection;
import com.pedacinhodemaria.modules.payment.gateway.ChargeCreationReadiness;
import com.pedacinhodemaria.modules.payment.gateway.FakePaymentGateway;
import com.pedacinhodemaria.modules.payment.gateway.OpenPixPaymentGateway;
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

    private static MockEnvironment profile(String name) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(name);
        return environment;
    }

    private static final PaymentProviderSelection NO_PROVIDER =
            new PaymentProviderSelection(new MockEnvironment(), "", false, false);
    private static final PaymentProviderSelection SIMULATED =
            new PaymentProviderSelection(profile("dev"), "fake", true, false);
    private static final PaymentProviderSelection REAL_CREATION_CLOSED =
            new PaymentProviderSelection(profile("prod"), "openpix", false, false);
    private static final PaymentProviderSelection REAL_CREATION_OPEN =
            new PaymentProviderSelection(profile("prod"), "openpix", false, true);

    private static GatewayOnlinePaymentAvailability availabilityOf(PaymentGateway gateway, PaymentProviderSelection selection) {
        return new GatewayOnlinePaymentAvailability(gateway, selection);
    }

    @Test
    void withoutAProviderTheOnlinePaymentIsUnavailable() {
        assertThat(availabilityOf(new UnavailablePaymentGateway(), NO_PROVIDER).isAvailable()).isFalse();
    }

    @Test
    void theAuthorizedSimulatedGatewayIsAvailable() {
        assertThat(availabilityOf(new FakePaymentGateway(), SIMULATED).isAvailable()).isTrue();
    }

    @Test
    void aReadyGatewayIsStillUnavailableWithoutTheCreationAuthorization() {
        assertThat(availabilityOf(new FakePaymentGateway(), NO_PROVIDER).isAvailable()).isFalse();
        assertThat(availabilityOf(new SwitchableGateway(new AtomicBoolean(true)), REAL_CREATION_CLOSED).isAvailable()).isFalse();
    }

    @Test
    void theOpenPixGatewayIsAvailableOnlyWhenCreationIsAuthorizedAndTheGatewayIsConfigured() {
        OpenPixPaymentGateway configured =
                new OpenPixPaymentGateway(RestClient.builder(), "https://api.woovi-sandbox.com", "app-id-ficticio");
        OpenPixPaymentGateway withoutCredential =
                new OpenPixPaymentGateway(RestClient.builder(), "https://api.woovi-sandbox.com", " ");

        assertThat(availabilityOf(configured, REAL_CREATION_OPEN).isAvailable()).isTrue();
        assertThat(availabilityOf(configured, REAL_CREATION_CLOSED).isAvailable()).isFalse();
        assertThat(availabilityOf(withoutCredential, REAL_CREATION_OPEN).isAvailable()).isFalse();
    }

    @Test
    void aGatewayThatDoesNotDeclareReadinessIsTreatedAsUnavailable() {
        assertThat(availabilityOf(mock(PaymentGateway.class), REAL_CREATION_OPEN).isAvailable()).isFalse();
    }

    @Test
    void availabilityRequiresBothTheAuthorizationAndTheReadinessAtEveryCall() {
        AtomicBoolean ready = new AtomicBoolean(true);
        GatewayOnlinePaymentAvailability availability = availabilityOf(new SwitchableGateway(ready), REAL_CREATION_OPEN);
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
