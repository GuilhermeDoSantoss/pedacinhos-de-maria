package com.pedacinhodemaria.modules.payment.gateway;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withBadRequest;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withRawStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withUnauthorizedRequest;

class MercadoPagoPaymentGatewayTest {

    private static final String BASE_URL = "https://api.mercadopago.com";
    private static final String TOKEN = "test-access-token";
    private static final String PAYMENT_ID = "5c1e9e2a-6b3e-4b9b-9c3a-1a2b3c4d5e6f";
    private static final String ORDER_URL = BASE_URL + "/v1/orders/" + CheckoutProFixtures.ORDER_ID;

    private RestClient.Builder restClientBuilder;
    private MockRestServiceServer mockServer;

    @BeforeEach
    void setUp() {
        restClientBuilder = RestClient.builder();
        mockServer = MockRestServiceServer.bindTo(restClientBuilder).build();
    }

    private MercadoPagoPaymentGateway buildGateway() {
        return CheckoutProFixtures.gateway(restClientBuilder, BASE_URL, TOKEN);
    }

    /**
     * A criação por Checkout Pro foi removida: o adapter recusa sempre, como rejeição definitiva, e nenhuma
     * requisição chega ao provedor (o servidor simulado não tem expectativa cadastrada e falharia se chamado).
     */
    @Test
    void aCriacaoDeCobrancaEhSempreRecusadaSemNenhumaChamadaAoProvedor() {
        MercadoPagoPaymentGateway gateway = buildGateway();

        assertThatThrownBy(() -> gateway.createPayment(new PaymentGatewayRequest(PAYMENT_ID, new BigDecimal("42.50"))))
                .isInstanceOf(PaymentGatewayValidationException.class)
                .isNotInstanceOf(PaymentGatewayUnavailableException.class)
                .hasMessageNotContaining(TOKEN);

        mockServer.verify();
    }

    @Test
    void oAdapterLegadoNuncaSeDeclaraProntoParaCriarCobrancas() {
        MercadoPagoPaymentGateway gateway = buildGateway();

        assertThat(gateway.canCreateCharges()).isFalse();
        assertThat(gateway.unavailableReason()).isNotBlank().doesNotContain(TOKEN);
        assertThat(gateway.providerName()).isEqualTo("MERCADOPAGO");
    }

    @Test
    void aConsultaEnviaOTokenNoCabecalhoENuncaCriaNada() {
        mockServer.expect(requestTo(ORDER_URL))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("Authorization", "Bearer " + TOKEN))
                .andRespond(withSuccess(CheckoutProFixtures.json(CheckoutProFixtures.approvedPix()), MediaType.APPLICATION_JSON));

        PaymentGatewayStatus status = buildGateway().fetchPayment(CheckoutProFixtures.ORDER_ID);

        assertThat(status.providerTransactionId()).isEqualTo(CheckoutProFixtures.ORDER_ID);
        mockServer.verify();
    }

    @Test
    void corpoVazioOuIlegivelNaConsultaEhRespostaInvalida() {
        mockServer.expect(requestTo(ORDER_URL)).andRespond(withSuccess("", MediaType.APPLICATION_JSON));
        mockServer.expect(requestTo(ORDER_URL)).andRespond(withSuccess("<html>erro</html>", MediaType.TEXT_HTML));

        assertThatThrownBy(() -> buildGateway().fetchPayment(CheckoutProFixtures.ORDER_ID))
                .isInstanceOf(PaymentGatewayInvalidResponseException.class);
        assertThatThrownBy(() -> buildGateway().fetchPayment(CheckoutProFixtures.ORDER_ID))
                .isInstanceOf(PaymentGatewayInvalidResponseException.class);
        mockServer.verify();
    }

    @Test
    void mapeia401ParaPaymentGatewayAuthenticationException() {
        mockServer.expect(requestTo(ORDER_URL)).andRespond(withUnauthorizedRequest());

        assertThatThrownBy(() -> buildGateway().fetchPayment(CheckoutProFixtures.ORDER_ID))
                .isInstanceOf(PaymentGatewayAuthenticationException.class);
        mockServer.verify();
    }

    @Test
    void mapeia403ParaPaymentGatewayAuthenticationException() {
        mockServer.expect(requestTo(ORDER_URL)).andRespond(withStatus(HttpStatus.FORBIDDEN));

        assertThatThrownBy(() -> buildGateway().fetchPayment(CheckoutProFixtures.ORDER_ID))
                .isInstanceOf(PaymentGatewayAuthenticationException.class);
        mockServer.verify();
    }

    @Test
    void mapeia400ParaPaymentGatewayValidationException() {
        mockServer.expect(requestTo(ORDER_URL)).andRespond(withBadRequest());

        assertThatThrownBy(() -> buildGateway().fetchPayment(CheckoutProFixtures.ORDER_ID))
                .isInstanceOf(PaymentGatewayValidationException.class);
        mockServer.verify();
    }

    @Test
    void mapeia404ParaPaymentGatewayValidationException() {
        mockServer.expect(requestTo(ORDER_URL)).andRespond(withStatus(HttpStatus.NOT_FOUND));

        assertThatThrownBy(() -> buildGateway().fetchPayment(CheckoutProFixtures.ORDER_ID))
                .isInstanceOf(PaymentGatewayValidationException.class);
        mockServer.verify();
    }

    @Test
    void mapeia422ParaPaymentGatewayValidationException() {
        mockServer.expect(requestTo(ORDER_URL)).andRespond(withStatus(HttpStatus.UNPROCESSABLE_ENTITY));

        assertThatThrownBy(() -> buildGateway().fetchPayment(CheckoutProFixtures.ORDER_ID))
                .isInstanceOf(PaymentGatewayValidationException.class);
        mockServer.verify();
    }

    @ParameterizedTest(name = "HTTP {0} na consulta é indisponibilidade ambígua")
    @ValueSource(ints = {500, 502, 503, 504})
    void mapeia5xxParaPaymentGatewayUnavailableException(int status) {
        mockServer.expect(requestTo(ORDER_URL)).andRespond(withRawStatus(status));

        assertThatThrownBy(() -> buildGateway().fetchPayment(CheckoutProFixtures.ORDER_ID))
                .isInstanceOf(PaymentGatewayUnavailableException.class);
        mockServer.verify();
    }

    @Test
    void mapeia409ParaPaymentGatewayConflictException() {
        mockServer.expect(requestTo(ORDER_URL)).andRespond(withStatus(HttpStatus.CONFLICT));

        assertThatThrownBy(() -> buildGateway().fetchPayment(CheckoutProFixtures.ORDER_ID))
                .isInstanceOf(PaymentGatewayConflictException.class);
        mockServer.verify();
    }

    @Test
    void mapeia429ParaPaymentGatewayRateLimitException() {
        mockServer.expect(requestTo(ORDER_URL)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));

        assertThatThrownBy(() -> buildGateway().fetchPayment(CheckoutProFixtures.ORDER_ID))
                .isInstanceOf(PaymentGatewayRateLimitException.class);
        mockServer.verify();
    }

    @Test
    void mapeia500ParaPaymentGatewayUnavailableException() {
        mockServer.expect(requestTo(ORDER_URL)).andRespond(withServerError());

        assertThatThrownBy(() -> buildGateway().fetchPayment(CheckoutProFixtures.ORDER_ID))
                .isInstanceOf(PaymentGatewayUnavailableException.class);
        mockServer.verify();
    }

    @Test
    void conexaoRecusadaMapeiaParaPaymentGatewayUnavailableException() {
        // Builder próprio, com timeout curto explícito, só para este teste —
        // independente do builder ligado ao MockRestServiceServer acima,
        // para o teste ser rápido e determinístico sem depender de rede.
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build());
        requestFactory.setReadTimeout(Duration.ofSeconds(2));
        RestClient.Builder isolatedBuilder = RestClient.builder().requestFactory(requestFactory);
        MercadoPagoPaymentGateway gateway =
                CheckoutProFixtures.gateway(isolatedBuilder, "http://127.0.0.1:1", TOKEN);

        assertThatThrownBy(() -> gateway.fetchPayment(CheckoutProFixtures.ORDER_ID))
                .isInstanceOf(PaymentGatewayUnavailableException.class);
    }

    @Test
    void mensagemDeErroNuncaContemOAccessToken() {
        mockServer.expect(requestTo(ORDER_URL)).andRespond(withUnauthorizedRequest());

        assertThatThrownBy(() -> buildGateway().fetchPayment(CheckoutProFixtures.ORDER_ID))
                .hasMessageNotContaining(TOKEN);
    }

    @Test
    void logsDeFalhaNuncaContemOTokenOuOCorpoDaResposta() {
        Logger gatewayLogger = (Logger) LoggerFactory.getLogger(MercadoPagoPaymentGateway.class);
        Level previousLevel = gatewayLogger.getLevel();
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        gatewayLogger.setLevel(Level.DEBUG);
        gatewayLogger.addAppender(appender);
        try {
            // O MockRestServiceServer exige que todas as expectativas sejam cadastradas
            // antes da primeira requisição.
            int[] statuses = {401, 418, 500};
            for (int status : statuses) {
                mockServer.expect(requestTo(ORDER_URL))
                        .andRespond(withRawStatus(status).body("corpo-sensivel-do-provedor"));
            }

            for (int i = 0; i < statuses.length; i++) {
                assertThatThrownBy(() -> buildGateway()
                        .fetchPayment(CheckoutProFixtures.ORDER_ID))
                        .hasMessageNotContaining("corpo-sensivel-do-provedor");
            }
            mockServer.verify();
        } finally {
            gatewayLogger.detachAppender(appender);
            gatewayLogger.setLevel(previousLevel);
            appender.stop();
        }

        assertThat(appender.list).isNotEmpty();
        assertThat(appender.list).allSatisfy(event -> {
            assertThat(event.getFormattedMessage())
                    .doesNotContain(TOKEN)
                    .doesNotContain("Bearer")
                    .doesNotContain("corpo-sensivel-do-provedor");
            assertThat(event.getThrowableProxy()).isNull();
        });
    }
}
