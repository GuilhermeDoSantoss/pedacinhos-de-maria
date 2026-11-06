package com.pedacinhodemaria.config;

import com.pedacinhodemaria.modules.payment.gateway.FakePaymentGateway;
import com.pedacinhodemaria.modules.payment.gateway.MercadoPagoPaymentGateway;
import com.pedacinhodemaria.modules.payment.gateway.UnavailablePaymentGateway;
import com.pedacinhodemaria.modules.payment.service.GatewayOnlinePaymentAvailability;
import com.pedacinhodemaria.modules.payment.service.OnlinePaymentAvailability;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Contexto Spring real com a seleção do provedor, os gateways e a disponibilidade: o que realmente é montado
 * em cada combinação de propriedades e perfis.
 */
class PaymentProviderWiringTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(RestClient.Builder.class, RestClient::builder)
            .withUserConfiguration(PaymentProviderSelection.class, GatewayOnlinePaymentAvailability.class,
                    FakePaymentGateway.class, UnavailablePaymentGateway.class, MercadoPagoRestClientConfig.class,
                    MercadoPagoPaymentGateway.class)
            .withPropertyValues("app.mercadopago.base-url=https://api.mercadopago.com",
                    "app.mercadopago.access-token=token-de-teste");

    @Test
    void withoutAnyConfigurationTheApplicationStartsWithOnlinePaymentClosed() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(UnavailablePaymentGateway.class);
            assertThat(context.getBean(OnlinePaymentAvailability.class).isAvailable()).isFalse();
        });
    }

    @Test
    void theSimulatedGatewayWithoutAuthorizationStopsTheApplication() {
        runner.withPropertyValues("app.payment.provider=fake", "spring.profiles.active=dev")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void theSimulatedGatewayWithAuthorizationButWithoutADevelopmentProfileStopsTheApplication() {
        runner.withPropertyValues("app.payment.provider=fake", "app.payment.simulation.allowed=true")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void theSimulatedGatewayIsRefusedInProductionEvenWhenAuthorized() {
        runner.withPropertyValues("app.payment.provider=fake", "app.payment.simulation.allowed=true",
                        "spring.profiles.active=dev,prod")
                .run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues("app.payment.provider=fake", "app.payment.simulation.allowed=true",
                        "spring.profiles.active=dev", "RENDER=true")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void theSimulatedGatewayWorksWhenExplicitlyAuthorizedInDevelopment() {
        runner.withPropertyValues("app.payment.provider=fake", "app.payment.simulation.allowed=true",
                        "spring.profiles.active=dev")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(FakePaymentGateway.class);
                    assertThat(context.getBean(OnlinePaymentAvailability.class).isAvailable()).isTrue();
                });
    }

    @Test
    void theRealProviderStartsButStaysUnavailableWhileThePayerIdentificationRequirementIsNotMet() {
        runner.withPropertyValues("app.payment.provider=mercadopago", "spring.profiles.active=prod")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(MercadoPagoPaymentGateway.class);
                    assertThat(context.getBean(OnlinePaymentAvailability.class).isAvailable()).isFalse();
                });
    }

    @Test
    void theRealProviderCombinedWithSimulationAuthorizationStopsTheApplication() {
        runner.withPropertyValues("app.payment.provider=mercadopago", "app.payment.simulation.allowed=true")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void anUnknownProviderStopsTheApplication() {
        runner.withPropertyValues("app.payment.provider=mercadpago").run(context -> assertThat(context).hasFailed());
    }
}
