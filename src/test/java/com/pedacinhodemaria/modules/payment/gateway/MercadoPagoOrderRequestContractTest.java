package com.pedacinhodemaria.modules.payment.gateway;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * Contrato do corpo enviado ao Mercado Pago, conforme a documentação oficial
 * atual da Orders API. Só prova o que NÓS enviamos; a aceitação real pela API
 * é verificada por MercadoPagoSandboxSmokeIT (execução explícita).
 */
class MercadoPagoOrderRequestContractTest {

    private static final String BASE_URL = "https://api.mercadopago.com";
    private static final String PAYMENT_ID = "5c1e9e2a-6b3e-4b9b-9c3a-1a2b3c4d5e6f";

    private RestClient.Builder builder;
    private MockRestServiceServer mockServer;

    @BeforeEach
    void setUp() {
        builder = RestClient.builder();
        mockServer = MockRestServiceServer.bindTo(builder).build();
    }

    @Test
    void corpoSegueOContratoOficialDeCriacaoDeOrderPix() {
        mockServer.expect(requestTo(BASE_URL + "/v1/orders"))
                .andExpect(jsonPath("$.type").value("online"))
                .andExpect(jsonPath("$.processing_mode").value("automatic"))
                .andExpect(jsonPath("$.external_reference").value(PAYMENT_ID))
                .andExpect(jsonPath("$.total_amount").value("42.50"))
                .andExpect(jsonPath("$.transactions.payments[0].amount").value("42.50"))
                .andExpect(jsonPath("$.transactions.payments[0].payment_method.id").value("pix"))
                .andExpect(jsonPath("$.transactions.payments[0].payment_method.type").value("bank_transfer"))
                .andExpect(jsonPath("$.transactions.payments[0].expiration_time").exists())
                .andExpect(jsonPath("$.expiration_time").doesNotExist())
                .andExpect(jsonPath("$.payer.email").value("comprador@example.com"))
                .andExpect(jsonPath("$.payer.first_name").value("APRO"))
                .andRespond(withSuccess(successBody(), MediaType.APPLICATION_JSON));

        gateway("comprador@example.com", "APRO")
                .createPayment(new PaymentGatewayRequest(PAYMENT_ID, new BigDecimal("42.50")));

        mockServer.verify();
    }

    @Test
    void valorComUmaCasaDecimalVaiComDuasCasas() {
        mockServer.expect(requestTo(BASE_URL + "/v1/orders"))
                .andExpect(jsonPath("$.total_amount").value("10.50"))
                .andExpect(jsonPath("$.transactions.payments[0].amount").value("10.50"))
                .andRespond(withSuccess(successBody(), MediaType.APPLICATION_JSON));

        gateway("comprador@example.com", null)
                .createPayment(new PaymentGatewayRequest(PAYMENT_ID, new BigDecimal("10.5")));

        mockServer.verify();
    }

    @Test
    void semPayerConfiguradoOCampoPayerEOmitido() {
        mockServer.expect(requestTo(BASE_URL + "/v1/orders"))
                .andExpect(jsonPath("$.payer").doesNotExist())
                .andRespond(withSuccess(successBody(), MediaType.APPLICATION_JSON));

        new MercadoPagoPaymentGateway(builder, BASE_URL, "test-access-token")
                .createPayment(new PaymentGatewayRequest(PAYMENT_ID, BigDecimal.TEN));

        mockServer.verify();
    }

    @Test
    void firstNameVazioEOmitidoMasEmailPermanece() {
        mockServer.expect(requestTo(BASE_URL + "/v1/orders"))
                .andExpect(jsonPath("$.payer.email").value("comprador@example.com"))
                .andExpect(jsonPath("$.payer.first_name").doesNotExist())
                .andRespond(withSuccess(successBody(), MediaType.APPLICATION_JSON));

        gateway("comprador@example.com", "")
                .createPayment(new PaymentGatewayRequest(PAYMENT_ID, BigDecimal.TEN));

        mockServer.verify();
    }

    @Test
    void valorComMaisDeDuasCasasFalhaAltoSemChamarOProvider() {
        MercadoPagoPaymentGateway gateway = gateway("comprador@example.com", null);

        assertThatThrownBy(() -> gateway.createPayment(new PaymentGatewayRequest(PAYMENT_ID, new BigDecimal("10.005"))))
                .isInstanceOf(ArithmeticException.class);

        mockServer.verify();
    }

    private MercadoPagoPaymentGateway gateway(String payerEmail, String payerFirstName) {
        return new MercadoPagoPaymentGateway(builder, BASE_URL, "test-access-token", payerEmail, payerFirstName);
    }

    private String successBody() {
        return """
                {"id":"ORD01example","transactions":{"payments":[{"id":"PAY01example","payment_method":{"qr_code":"00020126copiaecola"}}]}}
                """;
    }
}