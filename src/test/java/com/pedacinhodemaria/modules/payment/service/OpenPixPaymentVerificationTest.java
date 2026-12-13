package com.pedacinhodemaria.modules.payment.service;

import com.pedacinhodemaria.modules.order.service.ConfirmOrderPaymentUseCase;
import com.pedacinhodemaria.modules.payment.domain.ApplyEventResult;
import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.domain.PaymentEvent;
import com.pedacinhodemaria.modules.payment.domain.PaymentEventType;
import com.pedacinhodemaria.modules.payment.domain.PaymentStatus;
import com.pedacinhodemaria.modules.payment.gateway.OpenPixPaymentGateway;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayException;
import com.pedacinhodemaria.modules.payment.repository.PaymentRepository;
import com.pedacinhodemaria.shared.exception.PaymentVerificationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withRawStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * A regra de confirmação financeira (ProcessPaymentEventUseCase) com o adapter OpenPix real por baixo: um evento
 * que afirma "pago" só libera o pedido quando a consulta autenticada devolve a mesma referência, o valor integral
 * e a cobrança concluída. O evento, sozinho, nunca basta.
 */
class OpenPixPaymentVerificationTest {

    private static final String BASE_URL = "https://api.woovi-sandbox.com";
    private static final String PAYMENT_ID = "9a8b7c6d-0000-4000-8000-000000000001";
    private static final String CHARGE_URL = BASE_URL + "/api/v1/charge/" + PAYMENT_ID;

    private final PaymentRepository paymentRepository = mock(PaymentRepository.class);
    private final MongoTemplate mongoTemplate = mock(MongoTemplate.class);
    private final ConfirmOrderPaymentUseCase confirmOrderPaymentUseCase = mock(ConfirmOrderPaymentUseCase.class);
    private MockRestServiceServer server;
    private ProcessPaymentEventUseCase useCase;
    private Payment stored;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        useCase = new ProcessPaymentEventUseCase(paymentRepository, mongoTemplate,
                new OpenPixPaymentGateway(builder, BASE_URL, "app-id-ficticio"), confirmOrderPaymentUseCase);
        stored = Payment.builder().paymentId(PAYMENT_ID).orderCode("PM-ONL01").amount(new BigDecimal("30.90"))
                .status(PaymentStatus.PENDING).providerTransactionId(PAYMENT_ID).events(new ArrayList<>()).build();
        when(paymentRepository.findByPaymentId(PAYMENT_ID)).thenReturn(Optional.of(stored));
    }

    private static PaymentEvent approvedEvent() {
        return PaymentEvent.builder().providerEventId(PAYMENT_ID + ":PAYMENT_APPROVED")
                .type(PaymentEventType.PAYMENT_APPROVED).occurredAt(Instant.now()).receivedAt(Instant.now()).build();
    }

    private void providerAnswers(String status, String value, String correlationId) {
        server.expect(requestTo(CHARGE_URL)).andRespond(withSuccess("{\"charge\":{\"status\":\"" + status
                + "\",\"value\":" + value + ",\"correlationID\":\"" + correlationId + "\"}}", MediaType.APPLICATION_JSON));
    }

    private void assertNothingChanged() {
        assertThat(stored.getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(stored.getEvents()).isEmpty();
        verify(mongoTemplate, never()).findAndReplace(any(Query.class), any(Payment.class));
        verifyNoInteractions(confirmOrderPaymentUseCase);
    }

    @Test
    void aCompletedChargeWithTheFullValueReleasesTheOrder() {
        when(mongoTemplate.findAndReplace(any(Query.class), any(Payment.class))).thenAnswer(inv -> inv.getArgument(1));
        providerAnswers("COMPLETED", "3090", PAYMENT_ID);

        assertThat(useCase.execute(PAYMENT_ID, approvedEvent())).isEqualTo(ApplyEventResult.APPLIED);

        verify(confirmOrderPaymentUseCase).execute("PM-ONL01");
        server.verify();
    }

    @ParameterizedTest
    @CsvSource({
            "ACTIVE,3090",      // o evento diz pago, o provedor diz pendente
            "EXPIRED,3090",     // cobrança vencida
            "COMPLETED,3089",   // um centavo a menos
            "COMPLETED,309",    // valor em outra ordem de grandeza
            "COMPLETED,30900"})
    void anApprovalThatTheProviderDoesNotProveChangesNothing(String status, String value) {
        providerAnswers(status, value, PAYMENT_ID);

        assertThatThrownBy(() -> useCase.execute(PAYMENT_ID, approvedEvent()))
                .isInstanceOf(PaymentVerificationException.class);
        assertNothingChanged();
    }

    @Test
    void aChargeOfAnotherPaymentOrAnUnreachableProviderChangesNothing() {
        providerAnswers("COMPLETED", "3090", "outro-pagamento");
        assertThatThrownBy(() -> useCase.execute(PAYMENT_ID, approvedEvent())).isInstanceOf(PaymentGatewayException.class);
        assertNothingChanged();

        server.reset();
        server.expect(requestTo(CHARGE_URL)).andRespond(withRawStatus(503));
        assertThatThrownBy(() -> useCase.execute(PAYMENT_ID, approvedEvent())).isInstanceOf(PaymentGatewayException.class);
        assertNothingChanged();
    }
}
