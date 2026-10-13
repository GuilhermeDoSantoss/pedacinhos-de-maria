package com.pedacinhodemaria.modules.payment.gateway;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * Respostas 2xx inutilizáveis viram PaymentGatewayInvalidResponseException,
 * nunca NullPointerException nem um Payment persistido sem QR code.
 */
class MercadoPagoResponseHandlingTest {

    private static final String BASE_URL = "https://api.mercadopago.com";

    private MockRestServiceServer mockServer;
    private MercadoPagoPaymentGateway gateway;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        mockServer = MockRestServiceServer.bindTo(builder).build();
        gateway = new MercadoPagoPaymentGateway(builder, BASE_URL, "test-access-token");
    }

    @Test
    void corpoVazioEhRespostaInvalida() {
        respondWith(withSuccess());

        assertInvalidResponse();
    }

    @Test
    void corpoNaoJsonEhRespostaInvalida() {
        respondWith(withSuccess("isto nao e json", MediaType.APPLICATION_JSON));

        assertInvalidResponse();
    }

    @Test
    void orderSemIdEhRespostaInvalida() {
        respondJson("""
                {"transactions":{"payments":[{"id":"PAY1","payment_method":{"qr_code":"000201"}}]}}""");

        assertInvalidResponse();
    }

    @Test
    void orderSemPaymentsEhRespostaInvalida() {
        respondJson("""
                {"id":"ORD1","status":"processing"}""");

        assertInvalidResponse();
    }

    @Test
    void paymentSemQrCodeEhRespostaInvalida() {
        respondJson("""
                {"id":"ORD1","transactions":{"payments":[{"id":"PAY1","payment_method":{}}]}}""");

        assertInvalidResponse();
    }

    private void respondJson(String json) {
        respondWith(withSuccess(json, MediaType.APPLICATION_JSON));
    }

    private void respondWith(org.springframework.test.web.client.ResponseCreator creator) {
        mockServer.expect(requestTo(BASE_URL + "/v1/orders")).andRespond(creator);
    }

    private void assertInvalidResponse() {
        assertThatThrownBy(() -> gateway.createPayment(new PaymentGatewayRequest("pay-1", BigDecimal.TEN)))
                .isInstanceOf(PaymentGatewayInvalidResponseException.class);
        mockServer.verify();
    }
}