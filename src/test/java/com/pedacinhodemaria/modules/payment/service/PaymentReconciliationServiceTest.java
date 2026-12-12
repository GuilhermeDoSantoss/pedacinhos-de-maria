package com.pedacinhodemaria.modules.payment.service;

import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.domain.PaymentEvent;
import com.pedacinhodemaria.modules.payment.domain.PaymentEventType;
import com.pedacinhodemaria.modules.payment.domain.PaymentStatus;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGateway;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayAuthenticationException;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayConflictException;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayInvalidResponseException;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayRateLimitException;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayStatus;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayUnavailableException;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayValidationException;
import com.pedacinhodemaria.shared.exception.PaymentVerificationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PaymentReconciliationServiceTest {

    @Mock private PaymentGateway paymentGateway;
    @Mock private ProcessPaymentEventUseCase processPaymentEventUseCase;

    @InjectMocks
    private PaymentReconciliationService service;

    private Payment payment(String paymentId, PaymentStatus status, Instant expiresAt) {
        return Payment.builder().paymentId(paymentId).orderCode("PM-ONL01").status(status)
                .providerTransactionId("ORD-" + paymentId).expiresAt(expiresAt).build();
    }

    private Payment pendingUntil(Instant expiresAt) {
        return payment("p1", PaymentStatus.PENDING, expiresAt);
    }

    private Payment pendingPastItsDeadline() {
        return pendingUntil(Instant.now().minusSeconds(5));
    }

    private PaymentGatewayStatus providerStatus(Payment payment, PaymentEventType state) {
        return new PaymentGatewayStatus(
                payment.getProviderTransactionId(), payment.getPaymentId(), BigDecimal.TEN, "BRL", state);
    }

    private void givenProviderState(Payment payment, PaymentEventType state) {
        when(paymentGateway.fetchPayment(payment.getProviderTransactionId())).thenReturn(providerStatus(payment, state));
    }

    /** Depois do prazo a reconciliação cancela no provedor; o estado devolvido é o que o provedor confirmou. */
    private void givenCancellationLeavesTheProviderIn(Payment payment, PaymentEventType state) {
        when(paymentGateway.cancelPayment(payment.getProviderTransactionId())).thenReturn(providerStatus(payment, state));
    }

    private PaymentEvent appliedEvent(String paymentId) {
        ArgumentCaptor<PaymentEvent> event = ArgumentCaptor.forClass(PaymentEvent.class);
        verify(processPaymentEventUseCase).execute(eq(paymentId), event.capture());
        return event.getValue();
    }

    @Test
    void aFinalProviderStateIsAppliedWithTheSameEventIdTheWebhookUses() {
        Payment payment = pendingUntil(Instant.now().plus(3, ChronoUnit.MINUTES));
        givenProviderState(payment, PaymentEventType.PAYMENT_APPROVED);

        service.reconcile(payment);

        PaymentEvent event = appliedEvent("p1");
        assertThat(event.getProviderEventId()).isEqualTo("ORD-p1:PAYMENT_APPROVED");
        assertThat(event.getType()).isEqualTo(PaymentEventType.PAYMENT_APPROVED);
    }

    @Test
    void aPendingChargeInsideTheFiveMinuteWindowIsLeftAlone() {
        Payment payment = pendingUntil(Instant.now().plus(3, ChronoUnit.MINUTES));
        givenProviderState(payment, PaymentEventType.PROVIDER_ACCEPTED);

        service.reconcile(payment);

        verifyNoInteractions(processPaymentEventUseCase);
    }

    @ParameterizedTest
    @EnumSource(value = PaymentEventType.class, names = {"PAYMENT_CANCELLED", "PAYMENT_EXPIRED", "PAYMENT_FAILED"})
    void aChargePastItsDeadlineIsCancelledAndEndedOnlyWithTheFinalStateTheProviderConfirms(PaymentEventType finalState) {
        Payment payment = pendingPastItsDeadline();
        givenCancellationLeavesTheProviderIn(payment, finalState);

        service.reconcile(payment);

        PaymentEvent event = appliedEvent("p1");
        assertThat(event.getType()).isEqualTo(finalState);
        assertThat(event.getProviderEventId()).isEqualTo("ORD-p1:" + finalState);
        verify(paymentGateway, never()).fetchPayment(any());
    }

    @Test
    void aChargePaidWhileItWasBeingCancelledIsRecognisedWithTheEventIdTheWebhookUses() {
        Payment payment = pendingPastItsDeadline();
        givenCancellationLeavesTheProviderIn(payment, PaymentEventType.PAYMENT_APPROVED);

        service.reconcile(payment);

        PaymentEvent event = appliedEvent("p1");
        assertThat(event.getType()).isEqualTo(PaymentEventType.PAYMENT_APPROVED);
        assertThat(event.getProviderEventId()).isEqualTo("ORD-p1:PAYMENT_APPROVED");
    }

    @Test
    void aChargePastItsDeadlineThatTheProviderStillHoldsIsNeverEndedByTheLocalClock() {
        Payment payment = pendingPastItsDeadline();
        givenCancellationLeavesTheProviderIn(payment, PaymentEventType.PROVIDER_ACCEPTED);

        service.reconcile(payment);

        verifyNoInteractions(processPaymentEventUseCase);
    }

    static Stream<RuntimeException> failuresThatLeaveTheCancellationUnconfirmed() {
        return Stream.of(
                new PaymentGatewayUnavailableException("timeout ou 5xx"),
                new PaymentGatewayInvalidResponseException("resposta ilegível"),
                new PaymentGatewayRateLimitException("429"),
                new PaymentGatewayConflictException("409"),
                new PaymentGatewayAuthenticationException("401"),
                new PaymentGatewayValidationException("400"));
    }

    @ParameterizedTest
    @MethodSource("failuresThatLeaveTheCancellationUnconfirmed")
    void aCancellationThatCannotBeConfirmedLeavesTheChargeActiveAndEndsNothingLocally(RuntimeException failure) {
        Payment payment = pendingPastItsDeadline();
        when(paymentGateway.cancelPayment(payment.getProviderTransactionId())).thenThrow(failure);

        service.reconcile(payment);

        verifyNoInteractions(processPaymentEventUseCase);
        verify(paymentGateway, never()).fetchPayment(any());
    }

    @Test
    void anEventTheFinancialVerificationRejectsLeavesTheChargeActiveAndIsNotPropagated() {
        Payment payment = pendingPastItsDeadline();
        givenCancellationLeavesTheProviderIn(payment, PaymentEventType.PAYMENT_CANCELLED);
        when(processPaymentEventUseCase.execute(eq("p1"), any(PaymentEvent.class)))
                .thenThrow(new PaymentVerificationException("p1"));

        service.reconcile(payment);

        verify(processPaymentEventUseCase).execute(eq("p1"), any(PaymentEvent.class));
    }

    @Test
    void thePaymentIsOnlyCheckedOncePerTenSeconds() {
        Payment payment = pendingUntil(Instant.now().plus(3, ChronoUnit.MINUTES));
        givenProviderState(payment, PaymentEventType.PROVIDER_ACCEPTED);

        service.reconcile(payment);
        service.reconcile(payment);

        verify(paymentGateway, times(1)).fetchPayment("ORD-p1");
    }

    @Test
    void differentPaymentsAreThrottledIndependently() {
        Payment first = payment("p1", PaymentStatus.PENDING, Instant.now().plusSeconds(120));
        Payment second = payment("p2", PaymentStatus.PENDING, Instant.now().plusSeconds(120));
        givenProviderState(first, PaymentEventType.PROVIDER_ACCEPTED);
        givenProviderState(second, PaymentEventType.PROVIDER_ACCEPTED);

        service.reconcile(first);
        service.reconcile(second);

        verify(paymentGateway).fetchPayment("ORD-p1");
        verify(paymentGateway).fetchPayment("ORD-p2");
    }

    @Test
    void aFinishedPaymentIsNeverCheckedAgain() {
        service.reconcile(payment("p1", PaymentStatus.PAID, null));

        verifyNoInteractions(paymentGateway, processPaymentEventUseCase);
    }

    @Test
    void providerOutageIsSwallowedBecauseReconciliationIsBestEffort() {
        Payment payment = pendingUntil(Instant.now().plusSeconds(120));
        when(paymentGateway.fetchPayment(any())).thenThrow(new PaymentGatewayUnavailableException("fora do ar"));

        service.reconcile(payment);

        verifyNoInteractions(processPaymentEventUseCase);
    }
}
