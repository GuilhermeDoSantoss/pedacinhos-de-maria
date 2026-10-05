package com.pedacinhodemaria.modules.payment.gateway;

import com.pedacinhodemaria.config.MercadoPagoRestClientConfig;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Registra também MercadoPagoRestClientConfig e um RestClient.Builder
 * manual no contexto — sem isso, o cenário com app.payment.provider=
 * mercadopago falharia por falta de bean, não por causa do
 * @ConditionalOnProperty em si (ApplicationContextRunner não carrega as
 * auto-configurations do Spring Boot por padrão).
 */
class PaymentGatewaySelectionTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withBean(RestClient.Builder.class, RestClient::builder)
            .withUserConfiguration(FakePaymentGateway.class, MercadoPagoRestClientConfig.class,
                    MercadoPagoPaymentGateway.class)
            .withPropertyValues(
                    "app.mercadopago.base-url=https://api.mercadopago.com",
                    "app.mercadopago.access-token=");

    @Test
    void semPropriedadeApenasFakePaymentGatewayExiste() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(FakePaymentGateway.class);
            assertThat(context).doesNotHaveBean(MercadoPagoPaymentGateway.class);
        });
    }

    @Test
    void comProviderMercadopagoApenasMercadoPagoPaymentGatewayExiste() {
        contextRunner.withPropertyValues("app.payment.provider=mercadopago").run(context -> {
            assertThat(context).hasSingleBean(MercadoPagoPaymentGateway.class);
            assertThat(context).doesNotHaveBean(FakePaymentGateway.class);
        });
    }

    @Test
    void comProviderFakeExplicitoApenasFakePaymentGatewayExiste() {
        contextRunner.withPropertyValues("app.payment.provider=fake").run(context -> {
            assertThat(context).hasSingleBean(FakePaymentGateway.class);
            assertThat(context).doesNotHaveBean(MercadoPagoPaymentGateway.class);
        });
    }
}