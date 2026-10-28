package com.pedacinhodemaria.modules.payment.gateway;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pedacinhodemaria.modules.payment.gateway.mercadopago.MercadoPagoOrderResponse;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Contrato de leitura do DTO: nomes em snake_case, campos desconhecidos ignorados e o caminho do PIX intacto. */
class MercadoPagoOrderResponseTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void readsTheVerificationFieldsAndKeepsTheCreationFields() throws Exception {
        MercadoPagoOrderResponse response = mapper.readValue("""
                {"id":"ORD1","external_reference":"p1","status":"processed","status_detail":"accredited",
                 "total_amount":"30.90","currency":"BRL","campo_novo":"ignorado",
                 "transactions":{"payments":[{"id":"PAY1","date_of_expiration":"2026-10-28T20:00:00.000-03:00",
                 "payment_method":{"qr_code":"00020126pix","qr_code_base64":"AAA"}}]}}
                """, MercadoPagoOrderResponse.class);

        assertThat(response.id()).isEqualTo("ORD1");
        assertThat(response.externalReference()).isEqualTo("p1");
        assertThat(response.status()).isEqualTo("processed");
        assertThat(response.statusDetail()).isEqualTo("accredited");
        assertThat(response.totalAmount()).isEqualTo("30.90");
        assertThat(response.currency()).isEqualTo("BRL");
        assertThat(response.firstPayment()).hasValueSatisfying(payment -> {
            assertThat(payment.id()).isEqualTo("PAY1");
            assertThat(payment.dateOfExpiration()).isEqualTo("2026-10-28T20:00:00.000-03:00");
            assertThat(payment.qrCode()).isEqualTo("00020126pix");
            assertThat(payment.qrCodeBase64()).isEqualTo("AAA");
        });
    }

    @Test
    void aNumericTotalAmountIsReadAsText() throws Exception {
        MercadoPagoOrderResponse response = mapper.readValue(
                "{\"id\":\"ORD1\",\"total_amount\":30.9}", MercadoPagoOrderResponse.class);

        assertThat(response.totalAmount()).isEqualTo("30.9");
        assertThat(response.externalReference()).isNull();
        assertThat(response.firstPayment()).isEmpty();
    }
}