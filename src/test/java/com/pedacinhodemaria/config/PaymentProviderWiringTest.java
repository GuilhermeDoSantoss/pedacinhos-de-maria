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
    void theRealProviderStartsWithCreationClosedByDefaultEvenWhenTheCheckoutIsConfigured() {
        runner.withPropertyValues("app.payment.provider=mercadopago", "spring.profiles.active=prod",
                        "app.mercadopago.checkout.return-url=https://pedacinho.example.com/")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(MercadoPagoPaymentGateway.class);
                    assertThat(context.getBean(OnlinePaymentAvailability.class).isAvailable()).isFalse();
                });
    }

    @Test
    void theRealProviderCreatesChargesOnlyWithAuthorizationAndAConfiguredCheckout() {
        String[] base = {"app.payment.provider=mercadopago", "spring.profiles.active=prod"};
        runner.withPropertyValues(base).withPropertyValues("app.payment.online.creation-enabled=true")
                .run(context -> assertThat(context.getBean(OnlinePaymentAvailability.class).isAvailable())
                        .as("autorizado, sem URL de retorno").isFalse());
        runner.withPropertyValues(base).withPropertyValues(
                        "app.mercadopago.checkout.return-url=https://pedacinho.example.com/")
                .run(context -> assertThat(context.getBean(OnlinePaymentAvailability.class).isAvailable())
                        .as("URL de retorno, sem autorização").isFalse());
        runner.withPropertyValues(base).withPropertyValues("app.payment.online.creation-enabled=true",
                        "app.mercadopago.checkout.return-url=https://pedacinho.example.com/")
                .run(context -> assertThat(context.getBean(OnlinePaymentAvailability.class).isAvailable())
                        .as("autorizado e configurado").isTrue());
    }

    @Test
    void theCheckoutRestrictionsDefaultToEveryTypeExceptThePixOne() {
        runner.withPropertyValues("app.payment.provider=mercadopago", "app.payment.online.creation-enabled=true",
                        "app.mercadopago.checkout.return-url=https://pedacinho.example.com/",
                        "app.mercadopago.checkout.not-allowed-types=credit_card,bank_transfer")
                .run(context -> assertThat(context.getBean(OnlinePaymentAvailability.class).isAvailable())
                        .as("excluir o PIX fecha o pagamento online").isFalse());
    }

    @Test
    void anIncompleteRestrictionListNeverOpensTheOnlinePayment() {
        runner.withPropertyValues("app.payment.provider=mercadopago", "app.payment.online.creation-enabled=true",
                        "app.mercadopago.checkout.return-url=https://pedacinho.example.com/",
                        "app.mercadopago.checkout.not-allowed-types=credit_card,debit_card,ticket,account_money")
                .run(context -> assertThat(context.getBean(OnlinePaymentAvailability.class).isAvailable())
                        .as("sem wallet").isFalse());
    }

    @Test
    void theProviderRequestsAreBuiltWithExplicitTimeouts() {
        runner.withPropertyValues("app.payment.provider=mercadopago").run(context -> {
            assertThat(context).hasBean("mercadoPagoRequestFactory");
            assertThat(context.getBean("mercadoPagoRequestFactory"))
                    .isInstanceOf(org.springframework.http.client.JdkClientHttpRequestFactory.class);
        });
    }

    @Test
    void theCreationAuthorizationWithoutARealProviderStopsTheApplication() {
        runner.withPropertyValues("app.payment.online.creation-enabled=true")
                .run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues("app.payment.provider=fake", "app.payment.simulation.allowed=true",
                        "spring.profiles.active=dev", "app.payment.online.creation-enabled=true")
                .run(context -> assertThat(context).hasFailed());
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
