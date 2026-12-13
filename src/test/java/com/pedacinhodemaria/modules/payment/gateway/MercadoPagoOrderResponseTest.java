package com.pedacinhodemaria.modules.payment.gateway;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pedacinhodemaria.modules.payment.gateway.mercadopago.MercadoPagoOrderResponse;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Leitura tolerante da resposta do Checkout Pro: só o que o adapter usa, campos desconhecidos ignorados. */
class MercadoPagoOrderResponseTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void readsTheFieldsOfACreatedOrderAndIgnoresTheRest() throws Exception {
        String created = CheckoutProFixtures.json(CheckoutProFixtures.created());
        String json = "{\"campo_novo\":{\"x\":1}," + created.substring(1);

        MercadoPagoOrderResponse response = mapper.readValue(json, MercadoPagoOrderResponse.class);

        assertThat(response.id()).isEqualTo(CheckoutProFixtures.ORDER_ID);
        assertThat(response.checkoutUrl()).isEqualTo(CheckoutProFixtures.CHECKOUT_URL);
        assertThat(response.externalReference()).isEqualTo(CheckoutProFixtures.PAYMENT_ID);
        assertThat(response.totalAmount()).isEqualTo("30.90");
        assertThat(response.currency()).isEqualTo("BRL");
        assertThat(response.createdDate()).isEqualTo("2026-11-05T12:00:00.000Z");
        assertThat(response.expirationTime()).isEqualTo("PT30M");
        assertThat(response.accreditedPayment()).isEmpty();
    }

    @Test
    void readsTheAccreditedPixPaymentOfAProcessedOrder() throws Exception {
        MercadoPagoOrderResponse response = mapper.readValue(
                CheckoutProFixtures.json(CheckoutProFixtures.approvedPix()), MercadoPagoOrderResponse.class);

        assertThat(response.status()).isEqualTo("processed");
        assertThat(response.statusDetail()).isEqualTo("accredited");
        assertThat(response.totalPaidAmount()).isEqualTo("30.90");
        assertThat(response.accreditedPayment()).hasValueSatisfying(payment -> {
            assertThat(payment.methodId()).isEqualTo("pix");
            assertThat(payment.methodType()).isEqualTo("bank_transfer");
            assertThat(payment.paidAmount()).isEqualTo("30.90");
        });
    }

    @Test
    void aTransactionThatIsNotProcessedAndAccreditedIsNotAccredited() throws Exception {
        MercadoPagoOrderResponse response = mapper.readValue(CheckoutProFixtures.json(CheckoutProFixtures.fetched(
                "processing", "in_process", "processing", "in_process", "pix", "bank_transfer", null)),
                MercadoPagoOrderResponse.class);

        assertThat(response.accreditedPayment()).isEmpty();
    }

    @Test
    void anOrderWithoutTransactionsHasNoAccreditedPayment() throws Exception {
        assertThat(mapper.readValue("{}", MercadoPagoOrderResponse.class).accreditedPayment()).isEmpty();
        assertThat(mapper.readValue("{\"transactions\":{}}", MercadoPagoOrderResponse.class).accreditedPayment()).isEmpty();
        assertThat(mapper.readValue("{\"transactions\":{\"payments\":[null]}}", MercadoPagoOrderResponse.class)
                .accreditedPayment()).isEmpty();
    }
}