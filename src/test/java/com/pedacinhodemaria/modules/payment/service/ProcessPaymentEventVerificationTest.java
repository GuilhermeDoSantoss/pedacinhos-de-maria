package com.pedacinhodemaria.modules.payment.service;

import com.pedacinhodemaria.modules.order.service.ConfirmOrderPaymentUseCase;
import com.pedacinhodemaria.modules.payment.domain.ApplyEventResult;
import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.domain.PaymentEvent;
import com.pedacinhodemaria.modules.payment.domain.PaymentEventType;
import com.pedacinhodemaria.modules.payment.domain.PaymentStatus;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGateway;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayStatus;
import com.pedacinhodemaria.modules.payment.repository.PaymentRepository;
import com.pedacinhodemaria.shared.exception.PaymentVerificationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ProcessPaymentEventVerificationTest {

    private static final String PAYMENT_ID = "p1";

    @Mock private PaymentRepository paymentRepository;
    @Mock private MongoTemplate mongoTemplate;
    @Mock private PaymentGateway paymentGateway;
    @Mock private ConfirmOrderPaymentUseCase confirmOrderPaymentUseCase;

    @InjectMocks
    private ProcessPaymentEventUseCase useCase;

    private Payment payment(PaymentStatus status, List<PaymentEvent> events) {
        return Payment.builder().paymentId(PAYMENT_ID).orderCode("PM-ONL01").amount(new BigDecimal("30.9"))
                .status(status).providerTransactionId("ORD1").events(new ArrayList<>(events)).build();
    }

    private PaymentEvent event(PaymentEventType type) {
        return PaymentEvent.builder().providerEventId("ORD1:" + type).type(type)
                .occurredAt(Instant.now()).receivedAt(Instant.now()).build();
    }

    private PaymentGatewayStatus remote(PaymentEventType state, String reference, String amount, String currency) {
        return new PaymentGatewayStatus("ORD1", reference, new BigDecimal(amount), currency, state);
    }

    private void givenStoredPayment(Payment stored) {
        when(paymentRepository.findByPaymentId(PAYMENT_ID)).thenReturn(Optional.of(stored));
    }

    private void givenWritesSucceed() {
        when(mongoTemplate.findAndReplace(any(Query.class), any(Payment.class))).thenAnswer(inv -> inv.getArgument(1));
    }

    private void assertRejectedWithoutSideEffects(PaymentGatewayStatus providerAnswer) {
        assertRejectedWithoutSideEffects(PaymentEventType.PAYMENT_APPROVED, providerAnswer);
    }

    /** O evento afirma {@code claimed}, o provedor responde {@code providerAnswer}: nada pode mudar. */
    private void assertRejectedWithoutSideEffects(PaymentEventType claimed, PaymentGatewayStatus providerAnswer) {
        Payment stored = payment(PaymentStatus.PENDING, List.of());
        givenStoredPayment(stored);
        when(paymentGateway.fetchPayment("ORD1")).thenReturn(providerAnswer);

        assertThatThrownBy(() -> useCase.execute(PAYMENT_ID, event(claimed)))
                .isInstanceOf(PaymentVerificationException.class);

        assertThat(stored.getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(stored.getEvents()).isEmpty();
        verify(mongoTemplate, never()).findAndReplace(any(Query.class), any(Payment.class));
        verifyNoInteractions(confirmOrderPaymentUseCase);
    }

    @Test
    void approvalConfirmedByTheProviderIsAppliedAndReleasesTheOrder() {
        givenStoredPayment(payment(PaymentStatus.PENDING, List.of()));
        givenWritesSucceed();
        // 30.9 e 30.90 são o mesmo valor: a comparação não pode depender da escala
        when(paymentGateway.fetchPayment("ORD1"))
                .thenReturn(remote(PaymentEventType.PAYMENT_APPROVED, PAYMENT_ID, "30.90", "BRL"));

        ApplyEventResult result = useCase.execute(PAYMENT_ID, event(PaymentEventType.PAYMENT_APPROVED));

        assertThat(result).isEqualTo(ApplyEventResult.APPLIED);
        verify(confirmOrderPaymentUseCase).execute("PM-ONL01");
    }

    @Test
    void approvalStillPendingAtTheProviderIsRejectedSoTheDeliveryIsRetried() {
        assertRejectedWithoutSideEffects(remote(PaymentEventType.PROVIDER_ACCEPTED, PAYMENT_ID, "30.90", "BRL"));
    }

    @Test
    void approvalForAnotherReferenceIsRejected() {
        assertRejectedWithoutSideEffects(remote(PaymentEventType.PAYMENT_APPROVED, "outro-pagamento", "30.90", "BRL"));
    }

    @Test
    void approvalWithADifferentAmountIsRejected() {
        assertRejectedWithoutSideEffects(remote(PaymentEventType.PAYMENT_APPROVED, PAYMENT_ID, "30.00", "BRL"));
    }

    @Test
    void approvalInAnotherCurrencyIsRejected() {
        assertRejectedWithoutSideEffects(remote(PaymentEventType.PAYMENT_APPROVED, PAYMENT_ID, "30.90", "USD"));
    }

    @Test
    void approvalWithoutCurrencyIsRejected() {
        assertRejectedWithoutSideEffects(remote(PaymentEventType.PAYMENT_APPROVED, PAYMENT_ID, "30.90", null));
    }

    @Test
    void approvalWithCurrencyInTheWrongCaseIsRejected() {
        assertRejectedWithoutSideEffects(remote(PaymentEventType.PAYMENT_APPROVED, PAYMENT_ID, "30.90", "brl"));
    }

    @Test
    void approvalWithoutAmountIsRejected() {
        assertRejectedWithoutSideEffects(
                new PaymentGatewayStatus("ORD1", PAYMENT_ID, null, "BRL", PaymentEventType.PAYMENT_APPROVED));
    }

    @ParameterizedTest
    @CsvSource({"PAYMENT_FAILED,FAILED", "PAYMENT_EXPIRED,EXPIRED", "PAYMENT_CANCELLED,CANCELLED"})
    void aFailureClaimConfirmedByTheProviderEndsTheChargeAndNeverReleasesTheOrder(
            PaymentEventType claimed, PaymentStatus expectedStatus) {
        Payment stored = payment(PaymentStatus.PENDING, List.of());
        givenStoredPayment(stored);
        givenWritesSucceed();
        when(paymentGateway.fetchPayment("ORD1")).thenReturn(remote(claimed, PAYMENT_ID, "30.90", "BRL"));

        ApplyEventResult result = useCase.execute(PAYMENT_ID, event(claimed));

        assertThat(result).isEqualTo(ApplyEventResult.APPLIED);
        assertThat(stored.getStatus()).isEqualTo(expectedStatus);
        verify(paymentGateway).fetchPayment("ORD1");
        verifyNoInteractions(confirmOrderPaymentUseCase);
    }

    @ParameterizedTest
    @EnumSource(value = PaymentEventType.class, names = {"PAYMENT_FAILED", "PAYMENT_EXPIRED", "PAYMENT_CANCELLED"})
    void aFailureClaimStillPendingAtTheProviderIsRejectedSoTheDeliveryIsRetried(PaymentEventType claimed) {
        assertRejectedWithoutSideEffects(claimed, remote(PaymentEventType.PROVIDER_ACCEPTED, PAYMENT_ID, "30.90", "BRL"));
    }

    @ParameterizedTest
    @EnumSource(value = PaymentEventType.class, names = {"PAYMENT_FAILED", "PAYMENT_EXPIRED", "PAYMENT_CANCELLED"})
    void aFailureClaimWhileTheProviderSaysTheChargeWasPaidIsRejectedAndNeverEndsTheCharge(PaymentEventType claimed) {
        assertRejectedWithoutSideEffects(claimed, remote(PaymentEventType.PAYMENT_APPROVED, PAYMENT_ID, "30.90", "BRL"));
    }

    @ParameterizedTest
    @EnumSource(value = PaymentEventType.class, names = {"PAYMENT_FAILED", "PAYMENT_EXPIRED", "PAYMENT_CANCELLED"})
    void aFailureClaimForAnotherReferenceIsRejected(PaymentEventType claimed) {
        assertRejectedWithoutSideEffects(claimed, remote(claimed, "outro-pagamento", "30.90", "BRL"));
    }

    @Test
    void aRedeliveredFailureEventOfAnAlreadyEndedChargeIsADuplicateAndNeverAsksTheProvider() {
        PaymentEvent failure = event(PaymentEventType.PAYMENT_FAILED);
        givenStoredPayment(payment(PaymentStatus.FAILED, List.of(failure)));
        givenWritesSucceed();

        ApplyEventResult result = useCase.execute(PAYMENT_ID, failure);

        assertThat(result).isEqualTo(ApplyEventResult.DUPLICATE);
        verifyNoInteractions(paymentGateway, confirmOrderPaymentUseCase);
    }

    @ParameterizedTest
    @EnumSource(value = PaymentEventType.class, names = {"PAYMENT_FAILED", "PAYMENT_EXPIRED", "PAYMENT_CANCELLED"})
    void aFailureClaimArrivingAfterPaymentIsIgnoredAsOutOfOrderAndNeverAsksTheProvider(PaymentEventType claimed) {
        givenStoredPayment(payment(PaymentStatus.PAID, List.of()));
        givenWritesSucceed();

        ApplyEventResult result = useCase.execute(PAYMENT_ID, event(claimed));

        assertThat(result).isEqualTo(ApplyEventResult.IGNORED_OUT_OF_ORDER);
        verifyNoInteractions(paymentGateway);
        verify(confirmOrderPaymentUseCase).execute("PM-ONL01");
    }

    @Test
    void redeliveredApprovalOfAnAlreadyPaidPaymentStillHealsTheOrderWithoutAskingTheProvider() {
        PaymentEvent approval = event(PaymentEventType.PAYMENT_APPROVED);
        givenStoredPayment(payment(PaymentStatus.PAID, List.of(approval)));
        givenWritesSucceed();

        ApplyEventResult result = useCase.execute(PAYMENT_ID, approval);

        assertThat(result).isEqualTo(ApplyEventResult.DUPLICATE);
        verifyNoInteractions(paymentGateway);
        verify(confirmOrderPaymentUseCase).execute("PM-ONL01");
    }

    @Test
    void lateExpirationEventNeverCancelsAPaidPaymentNorTheOrder() {
        givenStoredPayment(payment(PaymentStatus.PAID, List.of()));
        givenWritesSucceed();

        ApplyEventResult result = useCase.execute(PAYMENT_ID, event(PaymentEventType.PAYMENT_EXPIRED));

        assertThat(result).isEqualTo(ApplyEventResult.IGNORED_OUT_OF_ORDER);
        verify(confirmOrderPaymentUseCase).execute("PM-ONL01");
    }
}
