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
        respondWith(CheckoutProFixtures.fetched(status, detail, status, detail, "pix", "bank_transfer", "30.90"));
    }

    private void respondWith(java.util.Map<String, Object> order) {
        order.put("id", "ORD1");
        order.put("external_reference", "p1");
        server.expect(requestTo(BASE_URL + "/v1/orders/ORD1"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("Authorization", "Bearer " + TOKEN))
                .andRespond(withSuccess(CheckoutProFixtures.json(order), MediaType.APPLICATION_JSON));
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

    // ---- aprovação exige evidência de PIX creditado ----

    private PaymentEventType fetchState(java.util.Map<String, Object> order) {
        respondWith(order);
        return gateway.fetchPayment("ORD1").state();
    }

    @Test
    void approvesOnlyAProcessedOrderWhoseAccreditedTransactionIsAPixForTheOrderAmount() {
        assertThat(fetchState(CheckoutProFixtures.approvedPix())).isEqualTo(PaymentEventType.PAYMENT_APPROVED);
    }

    @Test
    void anApprovedOrderPaidByAnotherMethodIsNeverApproved() {
        String[][] methods = {{"visa", "credit_card"}, {"master", "credit_card"}, {"debelo", "debit_card"},
                {"bolbradesco", "ticket"}, {"account_money", "account_money"}, {"pix", "credit_card"}};
        for (String[] method : methods) {
            server.reset();
            java.util.Map<String, Object> order = CheckoutProFixtures.fetched(
                    "processed", "accredited", "processed", "accredited", method[0], method[1], "30.90");
            order.put("total_paid_amount", "30.90");
            assertThat(fetchState(order)).as(method[0] + "/" + method[1]).isEqualTo(PaymentEventType.PROVIDER_ACCEPTED);
        }
    }

    @Test
    void anApprovedOrderWithoutAPaymentMethodOrWithoutAnAccreditedTransactionIsNeverApproved() {
        java.util.Map<String, Object> noMethod = CheckoutProFixtures.fetched(
                "processed", "accredited", "processed", "accredited", null, null, "30.90");
        assertThat(fetchState(noMethod)).isEqualTo(PaymentEventType.PROVIDER_ACCEPTED);

        server.reset();
        java.util.Map<String, Object> orderOnly = CheckoutProFixtures.created();
        orderOnly.put("status", "processed");
        orderOnly.put("status_detail", "accredited");
        assertThat(fetchState(orderOnly)).isEqualTo(PaymentEventType.PROVIDER_ACCEPTED);

        server.reset();
        java.util.Map<String, Object> transactionNotAccredited = CheckoutProFixtures.fetched(
                "processed", "accredited", "processing", "in_process", "pix", "bank_transfer", "30.90");
        assertThat(fetchState(transactionNotAccredited)).isEqualTo(PaymentEventType.PROVIDER_ACCEPTED);
    }

    @Test
    void anApprovedOrderWhoseAmountPaidDiffersFromTheOrderAmountIsNeverApproved() {
        java.util.Map<String, Object> shortPaid = CheckoutProFixtures.approvedPix();
        ((java.util.Map<String, Object>) ((java.util.List<?>) ((java.util.Map<?, ?>) shortPaid.get("transactions"))
                .get("payments")).get(0)).put("paid_amount", "20.00");
        assertThat(fetchState(shortPaid)).isEqualTo(PaymentEventType.PROVIDER_ACCEPTED);

        server.reset();
        java.util.Map<String, Object> totalPaidDiffers = CheckoutProFixtures.approvedPix();
        totalPaidDiffers.put("total_paid_amount", "35.90");
        assertThat(fetchState(totalPaidDiffers)).isEqualTo(PaymentEventType.PROVIDER_ACCEPTED);

        server.reset();
        java.util.Map<String, Object> unreadablePaid = CheckoutProFixtures.approvedPix();
        unreadablePaid.put("total_paid_amount", "trinta");
        assertThat(fetchState(unreadablePaid)).isEqualTo(PaymentEventType.PROVIDER_ACCEPTED);
    }

    @Test
    void theTransitionalAndFinalStatesOfTheCheckoutMapWithoutApproving() {
        Object[][] cases = {
                {"created", "created", PaymentEventType.PROVIDER_ACCEPTED},
                {"processing", "in_process", PaymentEventType.PROVIDER_ACCEPTED},
                {"processing", "pending_review_manual", PaymentEventType.PROVIDER_ACCEPTED},
                {"action_required", "waiting_capture", PaymentEventType.PROVIDER_ACCEPTED},
                {"failed", "processing_error", PaymentEventType.PAYMENT_FAILED},
                {"canceled", "canceled", PaymentEventType.PAYMENT_CANCELLED},
                {"refunded", "refunded", PaymentEventType.PROVIDER_ACCEPTED},
                {"processed", "refunded", PaymentEventType.PROVIDER_ACCEPTED},
                {"processed", "partially_refunded", PaymentEventType.PROVIDER_ACCEPTED},
        };
        for (Object[] c : cases) {
            server.reset();
            java.util.Map<String, Object> order = CheckoutProFixtures.fetched(
                    (String) c[0], (String) c[1], (String) c[0], (String) c[1], "pix", "bank_transfer", "30.90");
            assertThat(fetchState(order)).as(c[0] + "/" + c[1]).isEqualTo(c[2]);
        }
    }

    // ---- prova do valor pago, moeda e identidade da order ----

    private java.util.Map<String, Object> paidOrder(String amountPaidOnPayment, String totalPaidOnOrder) {
        java.util.Map<String, Object> order = CheckoutProFixtures.fetched(
                "processed", "accredited", "processed", "accredited", "pix", "bank_transfer", amountPaidOnPayment);
        if (totalPaidOnOrder != null) {
            order.put("total_paid_amount", totalPaidOnOrder);
        }
        return order;
    }

    @Test
    void approvalWithoutAnyEvidenceOfTheAmountPaidIsNeverAccepted() {
        assertThat(fetchState(paidOrder(null, null))).isEqualTo(PaymentEventType.PROVIDER_ACCEPTED);
        for (String blank : new String[]{"", "   "}) {
            server.reset();
            assertThat(fetchState(paidOrder(blank, blank))).as("[" + blank + "]").isEqualTo(PaymentEventType.PROVIDER_ACCEPTED);
        }
    }

    @Test
    void oneEvidenceOfTheAmountPaidIsEnoughWhenItIsExact() {
        assertThat(fetchState(paidOrder("30.90", null))).isEqualTo(PaymentEventType.PAYMENT_APPROVED);
        server.reset();
        assertThat(fetchState(paidOrder(null, "30.90"))).isEqualTo(PaymentEventType.PAYMENT_APPROVED);
        server.reset();
        assertThat(fetchState(paidOrder("30.9", "30.90"))).as("escala diferente, mesmo valor").isEqualTo(PaymentEventType.PAYMENT_APPROVED);
    }

    @Test
    void everyInformedEvidenceOfTheAmountPaidMustMatchTheOrderAmount() {
        String[][] mismatches = {{"30.90", "20.00"}, {"20.00", "30.90"}, {"30.90", "trinta"}, {"30,90", "30.90"},
                {"0", null}, {null, "-30.90"}, {"30.91", null}};
        for (String[] pair : mismatches) {
            server.reset();
            assertThat(fetchState(paidOrder(pair[0], pair[1]))).as(pair[0] + " / " + pair[1])
                    .isEqualTo(PaymentEventType.PROVIDER_ACCEPTED);
        }
    }

    @Test
    void approvalRequiresTheBrlCurrencyOnTheOrder() {
        for (String currency : new String[]{null, "", "USD", "brl", "BRL "}) {
            server.reset();
            java.util.Map<String, Object> order = CheckoutProFixtures.approvedPix();
            order.put("currency", currency);
            assertThat(fetchState(order)).as("[" + currency + "]").isEqualTo(PaymentEventType.PROVIDER_ACCEPTED);
        }
        server.reset();
        assertThat(fetchState(CheckoutProFixtures.approvedPix())).isEqualTo(PaymentEventType.PAYMENT_APPROVED);
    }

    @Test
    void theCurrencyIsReportedAsReceivedSoTheUseCaseCanRefuseItToo() {
        java.util.Map<String, Object> order = CheckoutProFixtures.approvedPix();
        order.put("currency", "USD");
        respondWith(order);

        assertThat(gateway.fetchPayment("ORD1").currency()).isEqualTo("USD");
    }

    @Test
    void onlyThePixMethodIdIsAcceptedEvenInsideTheBankTransferType() {
        String[][] methods = {{"outro_banco", "bank_transfer"}, {"pec", "bank_transfer"}, {"PIX", "bank_transfer"}, {"", "bank_transfer"}};
        for (String[] method : methods) {
            server.reset();
            java.util.Map<String, Object> order = CheckoutProFixtures.fetched(
                    "processed", "accredited", "processed", "accredited", method[0], method[1], "30.90");
            order.put("total_paid_amount", "30.90");
            assertThat(fetchState(order)).as(method[0]).isEqualTo(PaymentEventType.PROVIDER_ACCEPTED);
        }
    }

    @Test
    void anOrderDifferentFromTheOneQueriedIsAnInvalidResponse() {
        java.util.Map<String, Object> order = CheckoutProFixtures.approvedPix();
        order.put("id", "OUTRA-ORDER");
        order.put("external_reference", "p1");
        server.expect(requestTo(BASE_URL + "/v1/orders/ORD1"))
                .andRespond(withSuccess(CheckoutProFixtures.json(order), MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> gateway.fetchPayment("ORD1")).isInstanceOf(PaymentGatewayInvalidResponseException.class);
    }

    @Test
    void anOrderWithoutAnExternalReferenceIsAnInvalidResponseEvenWhenApproved() {
        java.util.Map<String, Object> order = CheckoutProFixtures.approvedPix();
        order.put("id", "ORD1");
        order.put("external_reference", null);
        server.expect(requestTo(BASE_URL + "/v1/orders/ORD1"))
                .andRespond(withSuccess(CheckoutProFixtures.json(order), MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> gateway.fetchPayment("ORD1")).isInstanceOf(PaymentGatewayInvalidResponseException.class);
    }
}
