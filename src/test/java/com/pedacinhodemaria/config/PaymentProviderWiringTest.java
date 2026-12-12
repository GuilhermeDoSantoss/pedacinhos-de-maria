package com.pedacinhodemaria.config;

import com.pedacinhodemaria.modules.payment.gateway.FakePaymentGateway;
import com.pedacinhodemaria.modules.payment.gateway.MercadoPagoPaymentGateway;
import com.pedacinhodemaria.modules.payment.gateway.OpenPixPaymentGateway;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGateway;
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
                    MercadoPagoPaymentGateway.class, OpenPixPaymentGateway.class)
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
    void theCreationAuthorizationWithoutARealProviderStopsTheApplication() {
        runner.withPropertyValues("app.payment.online.creation-enabled=true")
                .run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues("app.payment.provider=fake", "app.payment.simulation.allowed=true",
                        "spring.profiles.active=dev", "app.payment.online.creation-enabled=true")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void anUnknownProviderStopsTheApplication() {
        runner.withPropertyValues("app.payment.provider=openpx").run(context -> assertThat(context).hasFailed());
    }

    @Test
    void theLegacyProviderStartsOnlyForQueriesAndNeverOpensTheOnlinePayment() {
        String[] legacy = {"app.payment.provider=mercadopago", "spring.profiles.active=prod",
                "app.mercadopago.checkout.return-url=https://pedacinho.example.com/"};
        runner.withPropertyValues(legacy).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(PaymentGateway.class);
            assertThat(context).hasSingleBean(MercadoPagoPaymentGateway.class);
            assertThat(context).hasBean("mercadoPagoRequestFactory");
            assertThat(context.getBean(OnlinePaymentAvailability.class).isAvailable())
                    .as("mesmo com o checkout configurado").isFalse();
        });
        runner.withPropertyValues(legacy).withPropertyValues("app.payment.online.creation-enabled=true")
                .run(context -> assertThat(context).as("criar cobrança pelo provedor legado").hasFailed());
        runner.withPropertyValues(legacy).withPropertyValues("app.payment.simulation.allowed=true")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void openPixStartsWithCreationClosedAndOpensOnlyWithAuthorizationCredentialAndHttpsAddress() {
        String[] base = {"app.payment.provider=openpix", "spring.profiles.active=prod"};
        String[] configured = {"app.openpix.base-url=https://api.woovi-sandbox.com", "app.openpix.app-id=app-id-ficticio"};
        runner.withPropertyValues(base).withPropertyValues(configured).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(OpenPixPaymentGateway.class);
            assertThat(context.getBean(OnlinePaymentAvailability.class).isAvailable())
                    .as("configurado, sem autorização").isFalse();
        });
        runner.withPropertyValues(base).withPropertyValues("app.payment.online.creation-enabled=true")
                .run(context -> assertThat(context.getBean(OnlinePaymentAvailability.class).isAvailable())
                        .as("autorizado, sem credencial nem endereço").isFalse());
        runner.withPropertyValues(base).withPropertyValues("app.payment.online.creation-enabled=true",
                        "app.openpix.base-url=http://api.woovi-sandbox.com", "app.openpix.app-id=app-id-ficticio")
                .run(context -> assertThat(context.getBean(OnlinePaymentAvailability.class).isAvailable())
                        .as("autorizado, endereço sem https").isFalse());
        runner.withPropertyValues(base).withPropertyValues(configured)
                .withPropertyValues("app.payment.online.creation-enabled=true")
                .run(context -> assertThat(context.getBean(OnlinePaymentAvailability.class).isAvailable())
                        .as("autorizado e configurado").isTrue());
    }

    @Test
    void openPixCombinedWithSimulationAuthorizationStopsTheApplication() {
        runner.withPropertyValues("app.payment.provider=openpix", "app.payment.simulation.allowed=true")
                .run(context -> assertThat(context).hasFailed());
    }
}
