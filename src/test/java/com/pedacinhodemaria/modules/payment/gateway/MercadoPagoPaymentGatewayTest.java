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
import java.net.SocketTimeoutException;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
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

    private RestClient.Builder restClientBuilder;
    private MockRestServiceServer mockServer;

    @BeforeEach
    void setUp() {
        restClientBuilder = RestClient.builder();
        mockServer = MockRestServiceServer.bindTo(restClientBuilder).build();
    }

    private MercadoPagoPaymentGateway buildGateway() {
        return new MercadoPagoPaymentGateway(restClientBuilder, BASE_URL, TOKEN);
    }

    @Test
    void enviaAuthorizationIdempotencyKeyEExternalReferenceCorretos() {
        mockServer.expect(requestTo(BASE_URL + "/v1/orders"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer " + TOKEN))
                .andExpect(header("X-Idempotency-Key", PAYMENT_ID))
                .andExpect(jsonPath("$.external_reference").value(PAYMENT_ID))
                .andExpect(jsonPath("$.transactions.payments[0].payment_method.id").value("pix"))
                .andRespond(withSuccess(successResponseBody(), MediaType.APPLICATION_JSON));

        PaymentGatewayResponse response = buildGateway()
                .createPayment(new PaymentGatewayRequest(PAYMENT_ID, new BigDecimal("42.50")));

        assertThat(response.providerTransactionId()).isEqualTo("ORD01example");
        // copyPaste = texto (qr_code); qrCode = imagem (qr_code_base64); expiração = a do provider
        assertThat(response.copyPaste()).isEqualTo("00020126copiaecola");
        assertThat(response.qrCode()).isEqualTo("iVBORfake==");
        assertThat(response.expiresAt()).isEqualTo(Instant.parse("2026-10-08T17:32:10Z"));
        mockServer.verify();
    }

    @Test
    void mapeia401ParaPaymentGatewayAuthenticationException() {
        mockServer.expect(requestTo(BASE_URL + "/v1/orders")).andRespond(withUnauthorizedRequest());

        assertThatThrownBy(() -> buildGateway().createPayment(new PaymentGatewayRequest(PAYMENT_ID, BigDecimal.TEN)))
                .isInstanceOf(PaymentGatewayAuthenticationException.class);
        mockServer.verify();
    }

    @Test
    void mapeia403ParaPaymentGatewayAuthenticationException() {
        mockServer.expect(requestTo(BASE_URL + "/v1/orders")).andRespond(withStatus(HttpStatus.FORBIDDEN));

        assertThatThrownBy(() -> buildGateway().createPayment(new PaymentGatewayRequest(PAYMENT_ID, BigDecimal.TEN)))
                .isInstanceOf(PaymentGatewayAuthenticationException.class);
        mockServer.verify();
    }

    @Test
    void mapeia400ParaPaymentGatewayValidationException() {
        mockServer.expect(requestTo(BASE_URL + "/v1/orders")).andRespond(withBadRequest());

        assertThatThrownBy(() -> buildGateway().createPayment(new PaymentGatewayRequest(PAYMENT_ID, BigDecimal.TEN)))
                .isInstanceOf(PaymentGatewayValidationException.class);
        mockServer.verify();
    }

    @Test
    void mapeia404ParaPaymentGatewayValidationException() {
        mockServer.expect(requestTo(BASE_URL + "/v1/orders")).andRespond(withStatus(HttpStatus.NOT_FOUND));

        assertThatThrownBy(() -> buildGateway().createPayment(new PaymentGatewayRequest(PAYMENT_ID, BigDecimal.TEN)))
                .isInstanceOf(PaymentGatewayValidationException.class);
        mockServer.verify();
    }

    @Test
    void mapeia422ParaPaymentGatewayValidationException() {
        mockServer.expect(requestTo(BASE_URL + "/v1/orders")).andRespond(withStatus(HttpStatus.UNPROCESSABLE_ENTITY));

        assertThatThrownBy(() -> buildGateway().createPayment(new PaymentGatewayRequest(PAYMENT_ID, BigDecimal.TEN)))
                .isInstanceOf(PaymentGatewayValidationException.class);
        mockServer.verify();
    }

    /**
     * 408/425 (resposta que pode não ter chegado), 423 (mesma chave de idempotência em processamento),
     * 402 (variantes da Orders API podem devolvê-lo depois de a order existir) e 418 (4xx desconhecido):
     * na criação nenhum deles prova que a cobrança não foi criada, então não podem virar Validation.
     */
    @ParameterizedTest(name = "HTTP {0} na criação é resultado ambíguo, não rejeição")
    @ValueSource(ints = {402, 408, 418, 423, 425})
    void status4xxNaoClassificadoNaCriacaoEhResultadoAmbiguo(int status) {
        mockServer.expect(requestTo(BASE_URL + "/v1/orders")).andRespond(withRawStatus(status));

        assertThatThrownBy(() -> buildGateway().createPayment(new PaymentGatewayRequest(PAYMENT_ID, BigDecimal.TEN)))
                .isInstanceOf(PaymentGatewayUnavailableException.class)
                .isNotInstanceOf(PaymentGatewayValidationException.class)
                .hasMessageNotContaining(TOKEN);
        mockServer.verify();
    }

    @ParameterizedTest(name = "HTTP {0} na criação é indisponibilidade ambígua")
    @ValueSource(ints = {500, 502, 503, 504})
    void mapeia5xxParaPaymentGatewayUnavailableException(int status) {
        mockServer.expect(requestTo(BASE_URL + "/v1/orders")).andRespond(withRawStatus(status));

        assertThatThrownBy(() -> buildGateway().createPayment(new PaymentGatewayRequest(PAYMENT_ID, BigDecimal.TEN)))
                .isInstanceOf(PaymentGatewayUnavailableException.class);
        mockServer.verify();
    }

    @Test
    void timeoutDeLeituraSimuladoNaCriacaoEhResultadoAmbiguo() {
        // O provedor pode ter criado a order antes de a leitura da resposta estourar o prazo.
        mockServer.expect(requestTo(BASE_URL + "/v1/orders"))
                .andRespond(request -> {
                    throw new SocketTimeoutException("read timed out");
                });

        assertThatThrownBy(() -> buildGateway().createPayment(new PaymentGatewayRequest(PAYMENT_ID, BigDecimal.TEN)))
                .isInstanceOf(PaymentGatewayUnavailableException.class)
                .hasMessageNotContaining(TOKEN);
        mockServer.verify();
    }

    @Test
    void mapeia409ParaPaymentGatewayConflictException() {
        mockServer.expect(requestTo(BASE_URL + "/v1/orders")).andRespond(withStatus(HttpStatus.CONFLICT));

        assertThatThrownBy(() -> buildGateway().createPayment(new PaymentGatewayRequest(PAYMENT_ID, BigDecimal.TEN)))
                .isInstanceOf(PaymentGatewayConflictException.class);
        mockServer.verify();
    }

    @Test
    void mapeia429ParaPaymentGatewayRateLimitException() {
        mockServer.expect(requestTo(BASE_URL + "/v1/orders")).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));

        assertThatThrownBy(() -> buildGateway().createPayment(new PaymentGatewayRequest(PAYMENT_ID, BigDecimal.TEN)))
                .isInstanceOf(PaymentGatewayRateLimitException.class);
        mockServer.verify();
    }

    @Test
    void mapeia500ParaPaymentGatewayUnavailableException() {
        mockServer.expect(requestTo(BASE_URL + "/v1/orders")).andRespond(withServerError());

        assertThatThrownBy(() -> buildGateway().createPayment(new PaymentGatewayRequest(PAYMENT_ID, BigDecimal.TEN)))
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
                new MercadoPagoPaymentGateway(isolatedBuilder, "http://127.0.0.1:1", TOKEN);

        assertThatThrownBy(() -> gateway.createPayment(new PaymentGatewayRequest(PAYMENT_ID, BigDecimal.TEN)))
                .isInstanceOf(PaymentGatewayUnavailableException.class);
    }

    @Test
    void mensagemDeErroNuncaContemOAccessToken() {
        mockServer.expect(requestTo(BASE_URL + "/v1/orders")).andRespond(withUnauthorizedRequest());

        assertThatThrownBy(() -> buildGateway().createPayment(new PaymentGatewayRequest(PAYMENT_ID, BigDecimal.TEN)))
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
                mockServer.expect(requestTo(BASE_URL + "/v1/orders"))
                        .andRespond(withRawStatus(status).body("corpo-sensivel-do-provedor"));
            }

            for (int i = 0; i < statuses.length; i++) {
                assertThatThrownBy(() -> buildGateway()
                        .createPayment(new PaymentGatewayRequest(PAYMENT_ID, BigDecimal.TEN)))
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

    private String successResponseBody() {
        return """
                {
                  "id": "ORD01example",
                  "external_reference": "%s",
                  "status": "action_required",
                  "status_detail": "waiting_transfer",
                  "transactions": {
                    "payments": [
                      {
                        "id": "PAY01example",
                        "status": "action_required",
                        "status_detail": "waiting_transfer",
                        "date_of_expiration": "2026-10-08T14:32:10.000-03:00",
                        "payment_method": {
                          "qr_code": "00020126copiaecola",
                          "qr_code_base64": "iVBORfake=="
                        }
                      }
                    ]
                  }
                }
                """.formatted(PAYMENT_ID);
    }
}
