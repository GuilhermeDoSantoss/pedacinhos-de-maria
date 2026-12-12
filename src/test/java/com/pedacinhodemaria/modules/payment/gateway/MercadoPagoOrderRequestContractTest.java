package com.pedacinhodemaria.modules.payment.gateway;

import com.pedacinhodemaria.modules.payment.gateway.mercadopago.MercadoPagoOrderRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;

import static com.pedacinhodemaria.modules.payment.gateway.CheckoutProFixtures.CHECKOUT_URL;
import static com.pedacinhodemaria.modules.payment.gateway.CheckoutProFixtures.NOT_ALLOWED_TYPES;
import static com.pedacinhodemaria.modules.payment.gateway.CheckoutProFixtures.PAYMENT_ID;
import static com.pedacinhodemaria.modules.payment.gateway.CheckoutProFixtures.RETURN_URL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * Contrato HTTP de criação do Checkout Pro via Orders API: o que sai pela rede. O objeto payer nunca existe, o
 * valor é o calculado pelo backend, a referência é o paymentId e a chave de idempotência é estável.
 */
class MercadoPagoOrderRequestContractTest {

    private static final String BASE_URL = "https://api.mercadopago.com";

    private MockRestServiceServer server;
    private RestClient.Builder builder;

    @BeforeEach
    void setUp() {
        builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
    }

    private void expectCreate() {
        server.expect(requestTo(BASE_URL + "/v1/orders"))
                .andRespond(withSuccess(CheckoutProFixtures.json(CheckoutProFixtures.created()), MediaType.APPLICATION_JSON));
    }

    @Test
    void createsAManualOnlineOrderWithoutAnyPayerObject() {
        server.expect(requestTo(BASE_URL + "/v1/orders"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer test-access-token"))
                .andExpect(header("X-Idempotency-Key", PAYMENT_ID))
                .andExpect(jsonPath("$.type").value("online"))
                .andExpect(jsonPath("$.processing_mode").value("manual"))
                .andExpect(jsonPath("$.total_amount").value("30.90"))
                .andExpect(jsonPath("$.external_reference").value(PAYMENT_ID))
                .andExpect(jsonPath("$.expiration_time").value("PT30M"))
                .andExpect(jsonPath("$.payer").doesNotExist())
                .andExpect(jsonPath("$.payer.email").doesNotExist())
                .andExpect(jsonPath("$.transactions").doesNotExist())
                .andRespond(withSuccess(CheckoutProFixtures.json(CheckoutProFixtures.created()), MediaType.APPLICATION_JSON));

        CheckoutProFixtures.gateway(builder, BASE_URL, "test-access-token")
                .createPayment(new PaymentGatewayRequest(PAYMENT_ID, new BigDecimal("30.90")));

        server.verify();
    }

    @Test
    void aPayerPresentInTheRequestObjectIsNeverSentToTheProvider() {
        server.expect(requestTo(BASE_URL + "/v1/orders"))
                .andExpect(jsonPath("$.payer").doesNotExist())
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("comprador@"))))
                .andRespond(withSuccess(CheckoutProFixtures.json(CheckoutProFixtures.created()), MediaType.APPLICATION_JSON));

        CheckoutProFixtures.gateway(builder, BASE_URL, "test-access-token").createPayment(new PaymentGatewayRequest(
                PAYMENT_ID, new BigDecimal("30.90"), new PaymentGatewayRequest.Payer("comprador@example.com", "Maria")));

        server.verify();
    }

    @Test
    void sendsASingleGenericItemWhoseTotalIsTheBackendAmount() {
        server.expect(requestTo(BASE_URL + "/v1/orders"))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].title").value("Pedido Pedacinho de Maria"))
                .andExpect(jsonPath("$.items[0].unit_price").value("30.90"))
                .andExpect(jsonPath("$.items[0].quantity").value(1))
                .andExpect(jsonPath("$.description").doesNotExist())
                .andRespond(withSuccess(CheckoutProFixtures.json(CheckoutProFixtures.created()), MediaType.APPLICATION_JSON));

        CheckoutProFixtures.gateway(builder, BASE_URL, "t").createPayment(new PaymentGatewayRequest(PAYMENT_ID, new BigDecimal("30.90")));

        server.verify();
    }

    @Test
    void sendsTheReturnUrlsAndTheReturnBehaviorOfTheCheckout() {
        server.expect(requestTo(BASE_URL + "/v1/orders"))
                .andExpect(jsonPath("$.config.online.success_url").value(RETURN_URL))
                .andExpect(jsonPath("$.config.online.failure_url").value(RETURN_URL))
                .andExpect(jsonPath("$.config.online.pending_url").value(RETURN_URL))
                .andExpect(jsonPath("$.config.online.auto_return").value("all"))
                .andRespond(withSuccess(CheckoutProFixtures.json(CheckoutProFixtures.created()), MediaType.APPLICATION_JSON));

        CheckoutProFixtures.gateway(builder, BASE_URL, "t").createPayment(new PaymentGatewayRequest(PAYMENT_ID, new BigDecimal("30.90")));

        server.verify();
    }

    @Test
    void excludesEveryPaymentTypeExceptBankTransferWhichCarriesPix() {
        server.expect(requestTo(BASE_URL + "/v1/orders"))
                .andExpect(jsonPath("$.config.payment_method.not_allowed_types.length()").value(5))
                .andExpect(jsonPath("$.config.payment_method.not_allowed_types[0]").value("credit_card"))
                .andExpect(jsonPath("$.config.payment_method.not_allowed_types[?(@ == 'wallet')]").isNotEmpty())
                .andExpect(jsonPath("$.config.payment_method.not_allowed_types[?(@ == 'digital_wallet')]").isEmpty())
                .andExpect(jsonPath("$.config.payment_method.not_allowed_types[?(@ == 'bank_transfer')]").isEmpty())
                .andExpect(jsonPath("$.config.payment_method.not_allowed_ids").doesNotExist())
                .andRespond(withSuccess(CheckoutProFixtures.json(CheckoutProFixtures.created()), MediaType.APPLICATION_JSON));

        CheckoutProFixtures.gateway(builder, BASE_URL, "t").createPayment(new PaymentGatewayRequest(PAYMENT_ID, new BigDecimal("30.90")));

        server.verify();
    }

    @Test
    void theIdempotencyKeyIsTheSameOnEveryAttemptForTheSamePayment() {
        for (int attempt = 0; attempt < 2; attempt++) {
            server.expect(requestTo(BASE_URL + "/v1/orders")).andExpect(header("X-Idempotency-Key", PAYMENT_ID))
                    .andRespond(withSuccess(CheckoutProFixtures.json(CheckoutProFixtures.created()), MediaType.APPLICATION_JSON));
        }
        MercadoPagoPaymentGateway gateway = CheckoutProFixtures.gateway(builder, BASE_URL, "t");

        PaymentGatewayResponse first = gateway.createPayment(new PaymentGatewayRequest(PAYMENT_ID, new BigDecimal("30.90")));
        PaymentGatewayResponse second = gateway.createPayment(new PaymentGatewayRequest(PAYMENT_ID, new BigDecimal("30.90")));

        assertThat(first.providerTransactionId()).isEqualTo(second.providerTransactionId());
        server.verify();
    }

    @Test
    void anAmountWithMoreThanTwoDecimalPlacesIsNeverRoundedOrSent() {
        assertThatThrownBy(() -> CheckoutProFixtures.gateway(builder, BASE_URL, "t")
                .createPayment(new PaymentGatewayRequest(PAYMENT_ID, new BigDecimal("30.905"))))
                .isInstanceOf(ArithmeticException.class);
        server.verify();
    }

    @Test
    void withoutAValidReturnUrlOrWithoutRestrictionsNothingIsSent() {
        String[] invalidReturnUrls = {"", "  ", "http://pedacinho.example.com/", "pedacinho.example.com", "https://x.example.com/#frag",
                "https://user:senha@x.example.com/"};
        for (String url : invalidReturnUrls) {
            MercadoPagoPaymentGateway gateway = new MercadoPagoPaymentGateway(builder, BASE_URL, "t", url, NOT_ALLOWED_TYPES);
            assertThatThrownBy(() -> gateway.createPayment(new PaymentGatewayRequest(PAYMENT_ID, new BigDecimal("30.90"))))
                    .as(url).isInstanceOf(PaymentGatewayValidationException.class);
        }
        MercadoPagoPaymentGateway withoutRestrictions = new MercadoPagoPaymentGateway(builder, BASE_URL, "t", RETURN_URL, " , ");
        assertThatThrownBy(() -> withoutRestrictions.createPayment(new PaymentGatewayRequest(PAYMENT_ID, new BigDecimal("30.90"))))
                .isInstanceOf(PaymentGatewayValidationException.class);
        server.verify();
    }

    @Test
    void notAllowedIdsGoToTheProviderOnlyWhenConfigured() {
        server.expect(requestTo(BASE_URL + "/v1/orders"))
                .andExpect(jsonPath("$.config.payment_method.not_allowed_ids.length()").value(2))
                .andExpect(jsonPath("$.config.payment_method.not_allowed_ids[0]").value("pec"))
                .andExpect(jsonPath("$.config.payment_method.not_allowed_types.length()").value(5))
                .andRespond(withSuccess(CheckoutProFixtures.json(CheckoutProFixtures.created()), MediaType.APPLICATION_JSON));

        new MercadoPagoPaymentGateway(builder, BASE_URL, "t", RETURN_URL, NOT_ALLOWED_TYPES, "pec,outro_metodo", null)
                .createPayment(new PaymentGatewayRequest(PAYMENT_ID, new BigDecimal("30.90")));

        server.verify();
    }

    @Test
    void aConfigurationThatWouldOfferOtherMethodsNeverReachesTheProvider() {
        String[] incomplete = {
                "credit_card,debit_card,ticket,account_money",
                "credit_card,debit_card,ticket,wallet",
                "credit_card,debit_card,account_money,wallet",
                "digital_wallet,credit_card,debit_card,ticket,account_money",
                "credit_card,debit_card,ticket,account_money,wallet,bank_transfer",
                "credit_card,debit_card,ticket,account_money,wallet,pix",
                "credit_card,debit_card,ticket,account_money,wallet,Credit Card",
                "credit_card,debit_card,ticket,account_money,wallet,x\"y",
                "",
        };
        for (String types : incomplete) {
            MercadoPagoPaymentGateway gateway = new MercadoPagoPaymentGateway(builder, BASE_URL, "t", RETURN_URL, types);
            assertThatThrownBy(() -> gateway.createPayment(new PaymentGatewayRequest(PAYMENT_ID, new BigDecimal("30.90"))))
                    .as(types).isInstanceOf(PaymentGatewayValidationException.class);
            assertThat(gateway.canCreateCharges()).as(types).isFalse();
        }
        MercadoPagoPaymentGateway pixAmongIds =
                new MercadoPagoPaymentGateway(builder, BASE_URL, "t", RETURN_URL, NOT_ALLOWED_TYPES, "pix", null);
        assertThatThrownBy(() -> pixAmongIds.createPayment(new PaymentGatewayRequest(PAYMENT_ID, new BigDecimal("30.90"))))
                .isInstanceOf(PaymentGatewayValidationException.class);
        server.verify();
    }

    @Test
    void additionalDocumentedTypesBeyondTheRequiredOnesAreAccepted() {
        server.expect(requestTo(BASE_URL + "/v1/orders"))
                .andExpect(jsonPath("$.config.payment_method.not_allowed_types.length()").value(7))
                .andRespond(withSuccess(CheckoutProFixtures.json(CheckoutProFixtures.created()), MediaType.APPLICATION_JSON));

        new MercadoPagoPaymentGateway(builder, BASE_URL, "t", RETURN_URL, NOT_ALLOWED_TYPES + ",atm,digital_currency")
                .createPayment(new PaymentGatewayRequest(PAYMENT_ID, new BigDecimal("30.90")));

        server.verify();
    }

    @Test
    void theRequestObjectCarriesNoPayerComponentAtAll() {
        MercadoPagoOrderRequest request = MercadoPagoOrderRequest.forCheckoutPro(
                PAYMENT_ID, new BigDecimal("1.00"), Duration.ofMinutes(30), "Pedido", RETURN_URL, List.of("ticket"));

        assertThat(request.getClass().getRecordComponents())
                .extracting(component -> component.getName())
                .doesNotContain("payer", "transactions");
        assertThat(request.items()).hasSize(1);
    }

    @Test
    void theCheckoutUrlAndTheOrderIdAreReturnedForRedirection() {
        expectCreate();

        PaymentGatewayResponse response = CheckoutProFixtures.gateway(builder, BASE_URL, "t")
                .createPayment(new PaymentGatewayRequest(PAYMENT_ID, new BigDecimal("30.90")));

        assertThat(response.providerTransactionId()).isEqualTo(CheckoutProFixtures.ORDER_ID);
        assertThat(response.checkoutUrl()).isEqualTo(CHECKOUT_URL);
        assertThat(response.copyPaste()).isNull();
        assertThat(response.qrCode()).isNull();
    }
}
