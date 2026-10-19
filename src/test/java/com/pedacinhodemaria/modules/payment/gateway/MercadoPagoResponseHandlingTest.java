package com.pedacinhodemaria.modules.payment.gateway;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * Respostas 2xx inutilizáveis viram PaymentGatewayInvalidResponseException,
 * nunca NullPointerException nem um Payment persistido sem QR code ou sem a
 * expiração do provider. Cada caso inválido tem os demais campos corretos,
 * para o teste provar apenas o motivo que o nomeia.
 */
class MercadoPagoResponseHandlingTest {

    private static final String BASE_URL = "https://api.mercadopago.com";
    private static final String DATE = "2026-10-08T14:32:10.000-03:00";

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
        respondJson(order(null, payment(DATE, "000201", null)));

        assertInvalidResponse();
    }

    @Test
    void orderSemPaymentsEhRespostaInvalida() {
        respondJson("{\"id\":\"ORD1\",\"status\":\"processing\"}");

        assertInvalidResponse();
    }

    @Test
    void paymentSemQrCodeEhRespostaInvalida() {
        respondJson(order("ORD1", payment(DATE, null, null)));

        assertInvalidResponse();
    }

    @Test
    void paymentSemDateOfExpirationEhRespostaInvalida() {
        respondJson(order("ORD1", payment(null, "000201", null)));

        assertInvalidResponse();
    }

    @Test
    void dateOfExpirationForaDoFormatoIsoEhRespostaInvalida() {
        respondJson(order("ORD1", payment("amanha cedo", "000201", null)));

        assertInvalidResponse();
    }

    @Test
    void semImagemDoQrCodeMantemOTextoEDeixaQrCodeNulo() {
        respondJson(order("ORD1", payment(DATE, "000201", null)));

        PaymentGatewayResponse response = gateway.createPayment(new PaymentGatewayRequest("pay-1", BigDecimal.TEN));

        assertThat(response.copyPaste()).isEqualTo("000201");
        assertThat(response.qrCode()).isNull();
        assertThat(response.expiresAt()).isEqualTo(Instant.parse("2026-10-08T17:32:10Z"));
        mockServer.verify();
    }

    private static String payment(String dateOfExpiration, String qrCode, String qrCodeBase64) {
        StringBuilder method = new StringBuilder("{");
        if (qrCode != null) {
            method.append("\"qr_code\":\"").append(qrCode).append("\"");
        }
        if (qrCodeBase64 != null) {
            method.append(qrCode != null ? "," : "").append("\"qr_code_base64\":\"").append(qrCodeBase64).append("\"");
        }
        method.append("}");
        String date = dateOfExpiration == null ? "" : "\"date_of_expiration\":\"" + dateOfExpiration + "\",";
        return "{\"id\":\"PAY1\"," + date + "\"payment_method\":" + method + "}";
    }

    private static String order(String id, String payment) {
        String idPart = id == null ? "" : "\"id\":\"" + id + "\",";
        return "{" + idPart + "\"transactions\":{\"payments\":[" + payment + "]}}";
    }

    private void respondJson(String json) {
        respondWith(withSuccess(json, MediaType.APPLICATION_JSON));
    }

    private void respondWith(ResponseCreator creator) {
        mockServer.expect(requestTo(BASE_URL + "/v1/orders")).andRespond(creator);
    }

    private void assertInvalidResponse() {
        assertThatThrownBy(() -> gateway.createPayment(new PaymentGatewayRequest("pay-1", BigDecimal.TEN)))
                .isInstanceOf(PaymentGatewayInvalidResponseException.class);
        mockServer.verify();
    }
}
