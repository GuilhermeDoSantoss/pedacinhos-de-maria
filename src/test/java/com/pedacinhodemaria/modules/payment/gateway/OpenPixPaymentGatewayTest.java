package com.pedacinhodemaria.modules.payment.gateway;

import com.pedacinhodemaria.modules.payment.domain.PaymentEventType;
import com.pedacinhodemaria.testsupport.logging.LogCapture;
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

import java.math.BigDecimal;
import java.net.SocketTimeoutException;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withRawStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * Contrato do adapter OpenPix contra respostas simuladas, sem rede e sem credencial real. O que a documentação
 * pública não comprova (efeito do DELETE, consulta depois dele, cobrança devolvida por return_existing) é
 * tratado aqui pelo lado seguro e fica marcado como dependente de sandbox.
 */
class OpenPixPaymentGatewayTest {

    private static final String BASE_URL = "https://api.woovi-sandbox.com";
    private static final String APP_ID = "app-id-ficticio-de-teste";
    private static final String PAYMENT_ID = "5c1e9e2a-6b3e-4b9b-9c3a-1a2b3c4d5e6f";
    private static final String CREATE_URL = BASE_URL + "/api/v1/charge?return_existing=true";
    private static final String CHARGE_URL = BASE_URL + "/api/v1/charge/" + PAYMENT_ID;
    private static final String BR_CODE =
            "00020101021226810014br.gov.bcb.pix2559qr.ficticio.example/pix/ficticio5204000053039865802BR"
                    + "5917Pedacinho Ficticio6009Sao Paulo62070503***6304ABCD";
    private static final String EXPIRES = "2026-12-12T12:05:00.000Z";

    private RestClient.Builder restClientBuilder;
    private MockRestServiceServer server;

    @BeforeEach
    void setUp() {
        restClientBuilder = RestClient.builder();
        server = MockRestServiceServer.bindTo(restClientBuilder).build();
    }

    private OpenPixPaymentGateway gateway() {
        return new OpenPixPaymentGateway(restClientBuilder, BASE_URL, APP_ID);
    }

    private static PaymentGatewayRequest request(String amount) {
        return new PaymentGatewayRequest(PAYMENT_ID, new BigDecimal(amount));
    }

    private static String charge(String status, String value, String correlationId, String brCode, String expires) {
        StringBuilder json = new StringBuilder("{\"charge\":{");
        json.append("\"customer\":null,\"paymentLinkUrl\":\"https://ficticio.example/pay/x\"");
        if (status != null) json.append(",\"status\":\"").append(status).append('"');
        if (value != null) json.append(",\"value\":").append(value);
        if (correlationId != null) json.append(",\"correlationID\":\"").append(correlationId).append('"');
        if (brCode != null) json.append(",\"brCode\":\"").append(brCode).append('"');
        if (expires != null) json.append(",\"expiresDate\":\"").append(expires).append('"');
        return json.append("}}").toString();
    }

    private static String activeCharge() {
        return charge("ACTIVE", "4250", PAYMENT_ID, BR_CODE, EXPIRES);
    }

    private void expectCreate(String responseBody) {
        server.expect(requestTo(CREATE_URL)).andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(responseBody, MediaType.APPLICATION_JSON));
    }

    private void expectFetch(String responseBody) {
        server.expect(requestTo(CHARGE_URL)).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(responseBody, MediaType.APPLICATION_JSON));
    }

    // ---------------------------------------------------------------- criação

    @Test
    void createsTheChargeWithoutAnyBuyerDataAndReturnsTheCopyAndPasteCode() {
        server.expect(requestTo(CREATE_URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", APP_ID))
                .andExpect(jsonPath("$.correlationID").value(PAYMENT_ID))
                .andExpect(jsonPath("$.value").value(4250))
                .andExpect(jsonPath("$.expiresIn").value(300))
                .andExpect(jsonPath("$.customer").doesNotExist())
                .andExpect(jsonPath("$.length()").value(3))
                .andRespond(withSuccess(activeCharge(), MediaType.APPLICATION_JSON));

        PaymentGatewayResponse response = gateway().createPayment(request("42.50"));

        assertThat(response.copyPaste()).isEqualTo(BR_CODE);
        assertThat(response.providerTransactionId()).isEqualTo(PAYMENT_ID);
        assertThat(response.expiresAt()).isEqualTo(Instant.parse(EXPIRES));
        assertThat(response.checkoutUrl()).as("nunca há redirecionamento").isNull();
        assertThat(response.qrCode()).isNull();
        server.verify();
    }

    @ParameterizedTest
    @CsvSource({"0.01,1", "10,1000", "42.5,4250", "19.90,1990", "0.07,7", "1234.56,123456", "4.35,435"})
    void convertsReaisToExactCents(String amount, long cents) {
        server.expect(requestTo(CREATE_URL)).andExpect(jsonPath("$.value").value(cents))
                .andRespond(withSuccess(charge("ACTIVE", String.valueOf(cents), PAYMENT_ID, BR_CODE, EXPIRES),
                        MediaType.APPLICATION_JSON));

        assertThat(gateway().createPayment(request(amount)).copyPaste()).isEqualTo(BR_CODE);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1.00", "10.001", "0.005"})
    void neverSendsAnAmountThatIsNotAPositiveNumberOfCents(String amount) {
        assertThatThrownBy(() -> gateway().createPayment(request(amount)))
                .isInstanceOf(PaymentGatewayValidationException.class);
        server.verify(); // nenhuma requisição saiu
    }

    @Test
    void neverSendsARequestWithoutAmountOrReference() {
        assertThatThrownBy(() -> gateway().createPayment(new PaymentGatewayRequest(PAYMENT_ID, null)))
                .isInstanceOf(PaymentGatewayValidationException.class);
        assertThatThrownBy(() -> gateway().createPayment(new PaymentGatewayRequest(" ", new BigDecimal("1.00"))))
                .isInstanceOf(PaymentGatewayValidationException.class);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "nao-e-um-br-code", "000201", "000201 com\\nquebra de linha e mais texto para passar do minimo"})
    void aChargeWithoutAUsableCopyAndPasteCodeIsRejected(String brCode) {
        expectCreate(charge("ACTIVE", "4250", PAYMENT_ID, brCode, EXPIRES));

        assertThatThrownBy(() -> gateway().createPayment(request("42.50")))
                .isInstanceOf(PaymentGatewayInvalidResponseException.class);
    }

    @Test
    void aChargeWithoutTheCodeFieldIsRejected() {
        expectCreate(charge("ACTIVE", "4250", PAYMENT_ID, null, EXPIRES));

        assertThatThrownBy(() -> gateway().createPayment(request("42.50")))
                .isInstanceOf(PaymentGatewayInvalidResponseException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"4251", "425", "42.5", "0", "-4250", "\"abc\""})
    void aChargeWithADifferentValueIsRejected(String providerValue) {
        expectCreate(charge("ACTIVE", providerValue, PAYMENT_ID, BR_CODE, EXPIRES));

        assertThatThrownBy(() -> gateway().createPayment(request("42.50")))
                .isInstanceOf(PaymentGatewayInvalidResponseException.class);
    }

    @Test
    void aChargeForAnotherReferenceOrWithoutEssentialFieldsIsRejected() {
        String[] bodies = {
                charge("ACTIVE", "4250", "outro-pagamento", BR_CODE, EXPIRES),
                charge("ACTIVE", "4250", null, BR_CODE, EXPIRES),
                charge("ACTIVE", null, PAYMENT_ID, BR_CODE, EXPIRES),
                charge(null, "4250", PAYMENT_ID, BR_CODE, EXPIRES),
                charge("ACTIVE", "4250", PAYMENT_ID, BR_CODE, null),
                charge("ACTIVE", "4250", PAYMENT_ID, BR_CODE, "amanha"),
                "{}", "{\"charge\":null}", "{\"brCode\":\"" + BR_CODE + "\"}"};
        for (String body : bodies) {
            setUp();
            expectCreate(body);
            assertThatThrownBy(() -> gateway().createPayment(request("42.50"))).as(body)
                    .isInstanceOf(PaymentGatewayInvalidResponseException.class);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"COMPLETED", "EXPIRED", "QUALQUER_OUTRO"})
    void anExistingChargeThatIsNoLongerActiveIsNeverHandedToTheCustomer(String status) {
        // return_existing devolveu uma cobrança antiga com a mesma referência: ela existe, mas não é uma cobrança
        // nova e pagável. Vira conflito (a cobrança pode existir e até estar paga), nunca um código para o cliente.
        expectCreate(charge(status, "4250", PAYMENT_ID, BR_CODE, EXPIRES));

        assertThatThrownBy(() -> gateway().createPayment(request("42.50")))
                .isInstanceOf(PaymentGatewayConflictException.class);
    }

    @Test
    void repeatingTheCreationReturnsTheSameChargeInsteadOfAnotherOne() {
        expectCreate(activeCharge());
        expectCreate(activeCharge());
        OpenPixPaymentGateway gateway = gateway();

        PaymentGatewayResponse first = gateway.createPayment(request("42.50"));
        PaymentGatewayResponse second = gateway.createPayment(request("42.50"));

        assertThat(second).isEqualTo(first);
        server.verify(); // as duas chamadas levaram return_existing=true e a mesma referência
    }

    @ParameterizedTest
    @CsvSource({
            "400,PaymentGatewayValidationException", "404,PaymentGatewayValidationException",
            "422,PaymentGatewayValidationException", "401,PaymentGatewayAuthenticationException",
            "403,PaymentGatewayAuthenticationException", "409,PaymentGatewayConflictException",
            "429,PaymentGatewayRateLimitException", "408,PaymentGatewayUnavailableException",
            "423,PaymentGatewayUnavailableException", "500,PaymentGatewayUnavailableException",
            "502,PaymentGatewayUnavailableException", "503,PaymentGatewayUnavailableException"})
    void httpFailuresBecomeGatewayExceptionsWithoutTheProviderBody(int status, String exception) {
        server.expect(requestTo(CREATE_URL)).andRespond(withRawStatus(status)
                .body("{\"error\":\"corpo-do-provedor-nao-pode-vazar\"}").contentType(MediaType.APPLICATION_JSON));

        try (LogCapture logs = LogCapture.of(OpenPixPaymentGateway.class)) {
            assertThatThrownBy(() -> gateway().createPayment(request("42.50")))
                    .isInstanceOf(PaymentGatewayException.class)
                    .satisfies(ex -> assertThat(ex.getClass().getSimpleName()).isEqualTo(exception))
                    .hasMessageNotContaining("corpo-do-provedor").hasMessageNotContaining(APP_ID);
            logs.assertNoneContain("corpo-do-provedor", APP_ID, PAYMENT_ID);
            logs.assertNoThrowable();
        }
    }

    @Test
    void anUnreadableSuccessBodyIsAnInvalidResponse() {
        server.expect(requestTo(CREATE_URL)).andRespond(withSuccess("<html>manutenção</html>", MediaType.TEXT_HTML));

        assertThatThrownBy(() -> gateway().createPayment(request("42.50")))
                .isInstanceOf(PaymentGatewayInvalidResponseException.class);
    }

    @Test
    void aTimeoutIsAnAmbiguousResultAndTheChargeCanBeRecoveredByItsReference() {
        server.expect(requestTo(CREATE_URL)).andRespond(request -> {
            throw new SocketTimeoutException("Read timed out");
        });
        expectFetch(activeCharge());
        OpenPixPaymentGateway gateway = gateway();

        assertThatThrownBy(() -> gateway.createPayment(request("42.50")))
                .isInstanceOf(PaymentGatewayUnavailableException.class);

        // a cobrança pode ter sido criada: a referência (paymentId) é o bastante para encontrá-la
        PaymentGatewayStatus recovered = gateway.fetchPayment(PAYMENT_ID);
        assertThat(recovered.externalReference()).isEqualTo(PAYMENT_ID);
        assertThat(recovered.state()).isEqualTo(PaymentEventType.PROVIDER_ACCEPTED);
        assertThat(recovered.amount()).isEqualByComparingTo("42.50");
    }

    @Test
    void successfulCallsNeverLogTheCredentialTheCodeOrTheReference() {
        expectCreate(activeCharge());
        expectFetch(activeCharge());

        try (LogCapture logs = LogCapture.of(OpenPixPaymentGateway.class)) {
            OpenPixPaymentGateway gateway = gateway();
            gateway.logActivation();
            gateway.createPayment(request("42.50"));
            gateway.fetchPayment(PAYMENT_ID);
            logs.assertNoneContain(APP_ID, BR_CODE, PAYMENT_ID);
            logs.assertNoThrowable();
        }
    }

    // ---------------------------------------------------------------- configuração

    @ParameterizedTest
    @ValueSource(strings = {"", "   "})
    void withoutTheCredentialNothingIsSentAndCreationIsNotReady(String appId) {
        OpenPixPaymentGateway gateway = new OpenPixPaymentGateway(restClientBuilder, BASE_URL, appId);

        assertThat(gateway.canCreateCharges()).isFalse();
        assertThat(gateway.unavailableReason()).isNotBlank();
        assertThatThrownBy(() -> gateway.createPayment(request("42.50")))
                .isInstanceOf(PaymentGatewayAuthenticationException.class);
        assertThatThrownBy(() -> gateway.fetchPayment(PAYMENT_ID))
                .isInstanceOf(PaymentGatewayAuthenticationException.class);
        assertThatThrownBy(() -> gateway.cancelPayment(PAYMENT_ID))
                .isInstanceOf(PaymentGatewayAuthenticationException.class);
        server.verify();
    }

    @Test
    void aNullCredentialIsTreatedAsMissing() {
        assertThat(new OpenPixPaymentGateway(restClientBuilder, BASE_URL, null).canCreateCharges()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "http://api.openpix.com.br", "ftp://api.openpix.com.br", "api.openpix.com.br",
            "https://usuario:senha@api.openpix.com.br", "https://", "http://192.168.0.10:8080"})
    void anAddressThatIsNotHttpsIsRefusedBeforeAnyCall(String baseUrl) {
        OpenPixPaymentGateway gateway = new OpenPixPaymentGateway(restClientBuilder, baseUrl, APP_ID);

        assertThat(gateway.canCreateCharges()).isFalse();
        assertThat(gateway.unavailableReason()).doesNotContain(APP_ID);
        assertThatThrownBy(() -> gateway.createPayment(request("42.50")))
                .isInstanceOf(PaymentGatewayUnavailableException.class);
        assertThatThrownBy(() -> gateway.fetchPayment(PAYMENT_ID))
                .isInstanceOf(PaymentGatewayUnavailableException.class);
    }

    @Test
    void aConfiguredGatewayIsReadyAndNamesItsProvider() {
        OpenPixPaymentGateway gateway = gateway();

        assertThat(gateway.canCreateCharges()).isTrue();
        assertThat(gateway.unavailableReason()).isNull();
        assertThat(gateway.providerName()).isEqualTo("OPENPIX");
    }

    // ---------------------------------------------------------------- consulta

    @ParameterizedTest
    @CsvSource({"ACTIVE,PROVIDER_ACCEPTED", "COMPLETED,PAYMENT_APPROVED", "EXPIRED,PAYMENT_EXPIRED",
            "STATUS_DESCONHECIDO,PROVIDER_ACCEPTED"})
    void mapsTheChargeStatusToTheDomainState(String status, PaymentEventType expected) {
        expectFetch(charge(status, "4250", PAYMENT_ID, BR_CODE, EXPIRES));

        PaymentGatewayStatus remote = gateway().fetchPayment(PAYMENT_ID);

        assertThat(remote.state()).isEqualTo(expected);
        assertThat(remote.providerTransactionId()).isEqualTo(PAYMENT_ID);
        assertThat(remote.externalReference()).isEqualTo(PAYMENT_ID);
        assertThat(remote.amount()).isEqualByComparingTo("42.50");
        assertThat(remote.currency()).isEqualTo("BRL");
    }

    @Test
    void aQueriedChargeThatIsNotTheRequestedOneOrLacksEvidenceIsRejected() {
        String[] bodies = {
                charge("COMPLETED", "4250", "outro-pagamento", BR_CODE, EXPIRES),
                charge("COMPLETED", "4250", null, BR_CODE, EXPIRES),
                charge("COMPLETED", null, PAYMENT_ID, BR_CODE, EXPIRES),
                charge("COMPLETED", "42.5", PAYMENT_ID, BR_CODE, EXPIRES),
                charge("COMPLETED", "0", PAYMENT_ID, BR_CODE, EXPIRES),
                charge(null, "4250", PAYMENT_ID, BR_CODE, EXPIRES),
                "{}", "{\"charge\":null}"};
        for (String body : bodies) {
            setUp();
            expectFetch(body);
            assertThatThrownBy(() -> gateway().fetchPayment(PAYMENT_ID)).as(body)
                    .isInstanceOf(PaymentGatewayInvalidResponseException.class);
        }
    }

    @Test
    void theQueriedReferenceIsUriEncodedAndAuthenticated() {
        server.expect(requestTo(BASE_URL + "/api/v1/charge/ref%2Fcom%20barra"))
                .andExpect(method(HttpMethod.GET)).andExpect(header("Authorization", APP_ID))
                .andRespond(withSuccess(charge("ACTIVE", "100", "ref/com barra", BR_CODE, EXPIRES), MediaType.APPLICATION_JSON));

        assertThat(gateway().fetchPayment("ref/com barra").externalReference()).isEqualTo("ref/com barra");
        server.verify();
    }

    @Test
    void aChargeThatTheProviderDoesNotFindIsNotProofOfAnything() {
        server.expect(requestTo(CHARGE_URL)).andRespond(withStatus(HttpStatus.NOT_FOUND));

        assertThatThrownBy(() -> gateway().fetchPayment(PAYMENT_ID))
                .isInstanceOf(PaymentGatewayValidationException.class);
    }

    @Test
    void aBlankReferenceIsNeverQueried() {
        assertThatThrownBy(() -> gateway().fetchPayment(" ")).isInstanceOf(PaymentGatewayValidationException.class);
        assertThatThrownBy(() -> gateway().cancelPayment(null)).isInstanceOf(PaymentGatewayValidationException.class);
        server.verify();
    }

    // ---------------------------------------------------------------- cancelamento

    @ParameterizedTest
    @CsvSource({"COMPLETED,PAYMENT_APPROVED", "EXPIRED,PAYMENT_EXPIRED"})
    void aChargeAlreadyFinishedIsNeverDeleted(String status, PaymentEventType expected) {
        expectFetch(charge(status, "4250", PAYMENT_ID, BR_CODE, EXPIRES));

        assertThat(gateway().cancelPayment(PAYMENT_ID).state()).isEqualTo(expected);
        server.verify(); // só a consulta: nenhum DELETE
    }

    private void expectDelete() {
        server.expect(requestTo(CHARGE_URL)).andExpect(method(HttpMethod.DELETE))
                .andExpect(header("Authorization", APP_ID))
                .andRespond(withSuccess("{\"status\":\"OK\",\"id\":\"" + PAYMENT_ID + "\"}", MediaType.APPLICATION_JSON));
    }

    @ParameterizedTest
    @CsvSource({"ACTIVE,PROVIDER_ACCEPTED", "COMPLETED,PAYMENT_APPROVED", "EXPIRED,PAYMENT_EXPIRED"})
    void cancellingAnActiveChargeReportsOnlyWhatTheFollowingQueryProves(String statusAfter, PaymentEventType expected) {
        expectFetch(activeCharge());
        expectDelete();
        expectFetch(charge(statusAfter, "4250", PAYMENT_ID, BR_CODE, EXPIRES));

        // O "OK" do DELETE não é prova: ACTIVE depois dele continua pagável, e COMPLETED é um pagamento que chegou
        // durante o cancelamento.
        assertThat(gateway().cancelPayment(PAYMENT_ID).state()).isEqualTo(expected);
        server.verify();
    }

    @Test
    void aChargeThatDisappearsAfterTheDeleteHasAnUnknownStateAndStaysPayable() {
        expectFetch(activeCharge());
        expectDelete();
        server.expect(requestTo(CHARGE_URL)).andExpect(method(HttpMethod.GET)).andRespond(withStatus(HttpStatus.NOT_FOUND));

        // Dependente de sandbox: não está documentado se o código de uma cobrança apagada ainda pode ser pago.
        assertThatThrownBy(() -> gateway().cancelPayment(PAYMENT_ID)).isInstanceOf(PaymentGatewayException.class);
    }

    @Test
    void aRefusedDeleteIsFollowedByAQueryForTheRealState() {
        expectFetch(activeCharge());
        server.expect(requestTo(CHARGE_URL)).andExpect(method(HttpMethod.DELETE)).andRespond(withStatus(HttpStatus.BAD_REQUEST));
        expectFetch(charge("COMPLETED", "4250", PAYMENT_ID, BR_CODE, EXPIRES));

        assertThat(gateway().cancelPayment(PAYMENT_ID).state()).isEqualTo(PaymentEventType.PAYMENT_APPROVED);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 429, 500, 503})
    void anInconclusiveDeleteReportsNoState(int status) {
        expectFetch(activeCharge());
        server.expect(requestTo(CHARGE_URL)).andExpect(method(HttpMethod.DELETE)).andRespond(withRawStatus(status));

        assertThatThrownBy(() -> gateway().cancelPayment(PAYMENT_ID)).isInstanceOf(PaymentGatewayException.class);
        server.verify(); // sem segunda consulta: nada foi concluído
    }

    @Test
    void aFailedFirstQueryNeverLeadsToADelete() {
        server.expect(requestTo(CHARGE_URL)).andExpect(method(HttpMethod.GET)).andRespond(withRawStatus(503));

        assertThatThrownBy(() -> gateway().cancelPayment(PAYMENT_ID))
                .isInstanceOf(PaymentGatewayUnavailableException.class);
        server.verify();
    }
}
