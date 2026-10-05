package com.pedacinhodemaria.modules.payment.gateway;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withBadRequest;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withUnauthorizedRequest;

/**
 * Nenhum destes testes faz chamada de rede real. Os 8 primeiros usam
 * MockRestServiceServer, que intercepta no nível do ClientHttpRequestFactory
 * antes de qualquer socket abrir. O teste de conexão recusada usa um
 * RestClient próprio, com timeout curto explícito — deliberadamente
 * independente do RestClient de produção (ver MercadoPagoRestClientConfig),
 * para nunca depender de configuração externa nem arriscar ficar lento em
 * ambientes de rede diferentes.
 */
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
        RestClient restClient = restClientBuilder.baseUrl(BASE_URL).build();
        return new MercadoPagoPaymentGateway(restClient, TOKEN);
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
        assertThat(response.qrCode()).isEqualTo("00020126copiaecola");
        assertThat(response.copyPaste()).isEqualTo("00020126copiaecola");
        assertThat(response.expiresAt()).isNotNull();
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
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build());
        requestFactory.setReadTimeout(Duration.ofSeconds(2));
        RestClient restClient = RestClient.builder()
                .baseUrl("http://127.0.0.1:1")
                .requestFactory(requestFactory)
                .build();
        MercadoPagoPaymentGateway gateway = new MercadoPagoPaymentGateway(restClient, TOKEN);

        assertThatThrownBy(() -> gateway.createPayment(new PaymentGatewayRequest(PAYMENT_ID, BigDecimal.TEN)))
                .isInstanceOf(PaymentGatewayUnavailableException.class);
    }

    @Test
    void mensagemDeErroNuncaContemOAccessToken() {
        mockServer.expect(requestTo(BASE_URL + "/v1/orders")).andRespond(withUnauthorizedRequest());

        assertThatThrownBy(() -> buildGateway().createPayment(new PaymentGatewayRequest(PAYMENT_ID, BigDecimal.TEN)))
                .hasMessageNotContaining(TOKEN);
    }

    private String successResponseBody() {
        return """
                {
                  "id": "ORD01example",
                  "external_reference": "%s",
                  "status": "action_required",
                  "transactions": {
                    "payments": [
                      {
                        "id": "PAY01example",
                        "status": "processed",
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