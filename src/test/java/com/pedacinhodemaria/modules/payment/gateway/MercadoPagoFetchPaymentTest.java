package com.pedacinhodemaria.modules.payment.gateway;

import com.pedacinhodemaria.modules.payment.domain.PaymentEventType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.net.SocketTimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withRawStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/** Consulta de uma order existente (GET /v1/orders/{id}); só prova o que enviamos e como lemos a resposta. */
class MercadoPagoFetchPaymentTest {

    private static final String BASE_URL = "https://api.mercadopago.com";
    private static final String TOKEN = "test-access-token";

    private MockRestServiceServer server;
    private MercadoPagoPaymentGateway gateway;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        gateway = new MercadoPagoPaymentGateway(builder, BASE_URL, TOKEN);
    }

    private void respondWith(String status, String detail) {
        server.expect(requestTo(BASE_URL + "/v1/orders/ORD1"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("Authorization", "Bearer " + TOKEN))
                .andRespond(withSuccess("""
                        {"id":"ORD1","external_reference":"p1","status":"%s","status_detail":"%s",
                         "total_amount":"30.90","currency":"BRL","transactions":{"payments":[{"id":"PAY1"}]}}
                        """.formatted(status, detail), MediaType.APPLICATION_JSON));
    }

    @ParameterizedTest(name = "{0}/{1} vira {2}")
    @CsvSource({
            "processed, accredited, PAYMENT_APPROVED",
            "canceled, expired, PAYMENT_EXPIRED",
            "expired, expired, PAYMENT_EXPIRED",
            "canceled, canceled_by_payer, PAYMENT_CANCELLED",
            "failed, rejected, PAYMENT_FAILED",
            "action_required, waiting_transfer, PROVIDER_ACCEPTED",
    })
    void mapsTheProviderStateToTheDomainVocabulary(String status, String detail, PaymentEventType expected) {
        respondWith(status, detail);

        PaymentGatewayStatus result = gateway.fetchPayment("ORD1");

        assertThat(result.state()).isEqualTo(expected);
        assertThat(result.providerTransactionId()).isEqualTo("ORD1");
        assertThat(result.externalReference()).isEqualTo("p1");
        assertThat(result.amount()).isEqualByComparingTo("30.90");
        assertThat(result.currency()).isEqualTo("BRL");
        server.verify();
    }

    @Test
    void aResponseWithoutExternalReferenceIsInvalid() {
        server.expect(requestTo(BASE_URL + "/v1/orders/ORD1"))
                .andRespond(withSuccess("{\"id\":\"ORD1\",\"status\":\"processed\",\"total_amount\":\"10.00\"}",
                        MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> gateway.fetchPayment("ORD1")).isInstanceOf(PaymentGatewayInvalidResponseException.class);
    }

    @Test
    void anUnreadableAmountIsInvalid() {
        server.expect(requestTo(BASE_URL + "/v1/orders/ORD1"))
                .andRespond(withSuccess("{\"id\":\"ORD1\",\"external_reference\":\"p1\",\"total_amount\":\"dez\"}",
                        MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> gateway.fetchPayment("ORD1")).isInstanceOf(PaymentGatewayInvalidResponseException.class);
    }

    @Test
    void anUnknownOrderIsAValidationErrorWithoutLeakingTheToken() {
        server.expect(requestTo(BASE_URL + "/v1/orders/ORD1")).andRespond(withStatus(HttpStatus.NOT_FOUND));

        assertThatThrownBy(() -> gateway.fetchPayment("ORD1"))
                .isInstanceOf(PaymentGatewayValidationException.class)
                .hasMessageNotContaining(TOKEN);
    }

    @Test
    void aBadRequestOnFetchIsAValidationError() {
        server.expect(requestTo(BASE_URL + "/v1/orders/ORD1")).andRespond(withStatus(HttpStatus.BAD_REQUEST));

        assertThatThrownBy(() -> gateway.fetchPayment("ORD1"))
                .isInstanceOf(PaymentGatewayValidationException.class)
                .hasMessageNotContaining(TOKEN);
    }

    /**
     * Uma consulta que não respondeu de forma conclusiva não prova nada sobre a cobrança: 408/425/423/402/418
     * e 5xx são resultado ambíguo, nunca rejeição, e o chamador deve manter a cobrança como pagável.
     */
    @ParameterizedTest(name = "HTTP {0} on fetch is an ambiguous result")
    @ValueSource(ints = {402, 408, 418, 423, 425, 500, 503})
    void unclassifiedClientErrorsAndServerErrorsOnFetchAreAmbiguous(int status) {
        server.expect(requestTo(BASE_URL + "/v1/orders/ORD1")).andRespond(withRawStatus(status));

        assertThatThrownBy(() -> gateway.fetchPayment("ORD1"))
                .isInstanceOf(PaymentGatewayUnavailableException.class)
                .hasMessageNotContaining(TOKEN);
        server.verify();
    }

    @Test
    void aSimulatedReadTimeoutOnFetchIsAmbiguous() {
        server.expect(requestTo(BASE_URL + "/v1/orders/ORD1"))
                .andRespond(request -> {
                    throw new SocketTimeoutException("read timed out");
                });

        assertThatThrownBy(() -> gateway.fetchPayment("ORD1"))
                .isInstanceOf(PaymentGatewayUnavailableException.class)
                .hasMessageNotContaining(TOKEN);
        server.verify();
    }

    @Test
    void anAuthenticationFailureIsMappedWithoutLeakingTheToken() {
        server.expect(requestTo(BASE_URL + "/v1/orders/ORD1")).andRespond(withStatus(HttpStatus.UNAUTHORIZED));

        assertThatThrownBy(() -> gateway.fetchPayment("ORD1"))
                .isInstanceOf(PaymentGatewayAuthenticationException.class)
                .hasMessageNotContaining(TOKEN);
    }
}
