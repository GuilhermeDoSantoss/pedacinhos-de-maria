package com.pedacinhodemaria.modules.payment.gateway;

import com.pedacinhodemaria.config.MercadoPagoRestClientConfig;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;

/** Qual PaymentGateway existe no contexto para cada valor de app.payment.provider. */
class PaymentGatewaySelectionTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withBean(RestClient.Builder.class, RestClient::builder)
            .withUserConfiguration(FakePaymentGateway.class, MercadoPagoRestClientConfig.class,
                    MercadoPagoPaymentGateway.class, UnavailablePaymentGateway.class, OpenPixPaymentGateway.class)
            .withPropertyValues(
                    "app.mercadopago.base-url=https://api.mercadopago.com",
                    "app.mercadopago.access-token=");

    @Test
    void semPropriedadeApenasOGatewayIndisponivelExiste() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(UnavailablePaymentGateway.class);
            assertThat(context).doesNotHaveBean(FakePaymentGateway.class);
            assertThat(context).doesNotHaveBean(OpenPixPaymentGateway.class);
        });
    }

    @Test
    void comProviderVazioOuNoneApenasOGatewayIndisponivelExiste() {
        for (String value : new String[]{"", "   ", "none", "NONE"}) {
            contextRunner.withPropertyValues("app.payment.provider=" + value).run(context -> {
                assertThat(context).hasSingleBean(UnavailablePaymentGateway.class);
                assertThat(context).doesNotHaveBean(FakePaymentGateway.class);
                assertThat(context).doesNotHaveBean(OpenPixPaymentGateway.class);
            });
        }
    }

    @Test
    void comProviderDesconhecidoNenhumGatewayExiste() {
        contextRunner.withPropertyValues("app.payment.provider=openpx")
                .run(context -> assertThat(context).doesNotHaveBean(PaymentGateway.class));
    }

    @Test
    void comProviderMercadopagoApenasOGatewayLegadoExiste() {
        contextRunner.withPropertyValues("app.payment.provider=mercadopago").run(context -> {
            assertThat(context).hasSingleBean(PaymentGateway.class);
            assertThat(context).hasSingleBean(MercadoPagoPaymentGateway.class);
        });
    }

    @Test
    void comProviderFakeExplicitoApenasFakePaymentGatewayExiste() {
        contextRunner.withPropertyValues("app.payment.provider=fake").run(context -> {
            assertThat(context).hasSingleBean(FakePaymentGateway.class);
            assertThat(context).doesNotHaveBean(OpenPixPaymentGateway.class);
        });
    }

    @Test
    void comProviderOpenpixApenasOpenPixPaymentGatewayExiste() {
        // sem app.openpix.*: o gateway sobe mesmo sem credencial nem endereço e fica fechado para criar cobranças
        contextRunner.withPropertyValues("app.payment.provider=openpix").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(PaymentGateway.class);
            assertThat(context).hasSingleBean(OpenPixPaymentGateway.class);
            assertThat(context.getBean(OpenPixPaymentGateway.class).canCreateCharges()).isFalse();
        });
    }

    @Test
    void semOpenpixSelecionadoOGatewayOpenPixNaoExiste() {
        for (String value : new String[]{"", "none", "fake", "mercadopago"}) {
            contextRunner.withPropertyValues("app.payment.provider=" + value)
                    .run(context -> assertThat(context).as(value).doesNotHaveBean(OpenPixPaymentGateway.class));
        }
    }
}
