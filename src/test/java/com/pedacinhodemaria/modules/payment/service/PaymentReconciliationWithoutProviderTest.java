package com.pedacinhodemaria.modules.payment.service;

import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.domain.PaymentMode;
import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.domain.PaymentEvent;
import com.pedacinhodemaria.modules.payment.domain.PaymentEventType;
import com.pedacinhodemaria.modules.payment.domain.PaymentStatus;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGateway;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayRequest;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayStatus;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayUnavailableException;
import com.pedacinhodemaria.modules.payment.gateway.UnavailablePaymentGateway;
import com.pedacinhodemaria.modules.payment.repository.PaymentRepository;
import com.pedacinhodemaria.modules.payment.support.InMemoryPaymentReservationRepository;
import com.pedacinhodemaria.modules.payment.support.MutableClock;
import com.pedacinhodemaria.modules.order.service.ConfirmOrderPaymentUseCase;
import com.pedacinhodemaria.shared.exception.PaymentNotAllowedException;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * A autorização para criar cobranças novas é independente da capacidade de consultar, cancelar e reconciliar as
 * já existentes. Sem provedor nenhum, nada é inventado: o estado local fica intacto e o evento falha de forma
 * recuperável, para ser reprocessado quando houver provedor.
 */
class PaymentReconciliationWithoutProviderTest {

    private static final Instant NOW = Instant.parse("2026-11-05T12:00:00Z");

    private Payment pendingCharge(Instant expiresAt) {
        return pendingCharge("p1", expiresAt);
    }

    private Payment pendingCharge(String paymentId, Instant expiresAt) {
        return Payment.builder().paymentId(paymentId).orderCode("PM-ONL01").status(PaymentStatus.PENDING)
                .amount(new BigDecimal("30.90")).providerTransactionId("ORD-" + paymentId).expiresAt(expiresAt).build();
    }

    @Test
    void withNoProviderReconciliationLeavesTheLocalStateAloneAndNeverPropagates() {
        ProcessPaymentEventUseCase process = mock(ProcessPaymentEventUseCase.class);
        PaymentReconciliationService service = new PaymentReconciliationService(
                new UnavailablePaymentGateway(), process, mock(OrphanChargeNeutralizer.class));

        Payment insideWindow = pendingCharge("p-inside", Instant.now().plusSeconds(180));
        Payment pastDeadline = pendingCharge("p-past", Instant.now().minusSeconds(5));

        assertThatCode(() -> service.reconcile(insideWindow)).doesNotThrowAnyException();
        assertThatCode(() -> service.reconcile(pastDeadline)).doesNotThrowAnyException();

        verifyNoInteractions(process);
        assertThat(insideWindow.getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(pastDeadline.getStatus()).isEqualTo(PaymentStatus.PENDING);
    }

    @Test
    void anApprovalEventWithNoProviderFailsRecoverablyWithoutWritingOrReleasingTheOrder() {
        PaymentRepository payments = mock(PaymentRepository.class);
        MongoTemplate mongo = mock(MongoTemplate.class);
        ConfirmOrderPaymentUseCase confirm = mock(ConfirmOrderPaymentUseCase.class);
        Payment payment = pendingCharge(NOW.plusSeconds(120));
        when(payments.findByPaymentId("p1")).thenReturn(Optional.of(payment));
        ProcessPaymentEventUseCase useCase =
                new ProcessPaymentEventUseCase(payments, mongo, new UnavailablePaymentGateway(), confirm);
        PaymentEvent approval = PaymentEvent.builder().providerEventId("ORD-p1:PAYMENT_APPROVED")
                .type(PaymentEventType.PAYMENT_APPROVED).occurredAt(NOW).receivedAt(NOW).build();

        assertThatThrownBy(() -> useCase.execute("p1", approval))
                .isInstanceOf(PaymentGatewayUnavailableException.class);

        verifyNoInteractions(mongo, confirm);
    }

    @Test
    void anEndedStateEventWithNoProviderIsNotAppliedEither() {
        PaymentRepository payments = mock(PaymentRepository.class);
        MongoTemplate mongo = mock(MongoTemplate.class);
        ConfirmOrderPaymentUseCase confirm = mock(ConfirmOrderPaymentUseCase.class);
        when(payments.findByPaymentId("p1")).thenReturn(Optional.of(pendingCharge(NOW.plusSeconds(120))));
        ProcessPaymentEventUseCase useCase =
                new ProcessPaymentEventUseCase(payments, mongo, new UnavailablePaymentGateway(), confirm);
        PaymentEvent expired = PaymentEvent.builder().providerEventId("ORD-p1:PAYMENT_EXPIRED")
                .type(PaymentEventType.PAYMENT_EXPIRED).occurredAt(NOW).receivedAt(NOW).build();

        assertThatThrownBy(() -> useCase.execute("p1", expired)).isInstanceOf(PaymentGatewayUnavailableException.class);

        verifyNoInteractions(mongo, confirm);
    }

    @Test
    void closingTheCreationOfNewChargesDoesNotStopReconciliationOfExistingOnes() {
        PaymentGateway gateway = mock(PaymentGateway.class);
        ProcessPaymentEventUseCase process = mock(ProcessPaymentEventUseCase.class);
        PaymentReconciliationService reconciliation = new PaymentReconciliationService(
                gateway, process, mock(OrphanChargeNeutralizer.class));
        MutableClock clock = new MutableClock(NOW);
        InMemoryPaymentReservationRepository reservations = new InMemoryPaymentReservationRepository();
        PaymentChargeCreator creator = new PaymentChargeCreator(reservations, gateway,
                new OrphanChargeNeutralizer(gateway, reservations, clock),
                new PaymentCreationPolicy(Duration.ofSeconds(45), Duration.ZERO), clock, () -> false);

        Order order = Order.builder().orderCode("PM-A1001").paymentMode(PaymentMode.ONLINE)
                .status(OrderStatus.PENDING_PAYMENT).totalPrice(new BigDecimal("30.90")).build();
        assertThatThrownBy(() -> creator.createNew(order)).isInstanceOf(PaymentNotAllowedException.class);

        Payment existing = pendingCharge(Instant.now().plusSeconds(180));
        when(gateway.fetchPayment("ORD-p1")).thenReturn(new PaymentGatewayStatus(
                "ORD-p1", "p1", new BigDecimal("30.90"), "BRL", PaymentEventType.PAYMENT_APPROVED));

        reconciliation.reconcile(existing);

        verify(gateway).fetchPayment("ORD-p1");
        verify(process).execute(eq("p1"), any(PaymentEvent.class));
        verify(gateway, never()).createPayment(any(PaymentGatewayRequest.class));
    }

    @Test
    void closingTheCreationDoesNotStopTheCancellationOfAnExpiredCharge() {
        PaymentGateway gateway = mock(PaymentGateway.class);
        ProcessPaymentEventUseCase process = mock(ProcessPaymentEventUseCase.class);
        PaymentReconciliationService reconciliation = new PaymentReconciliationService(
                gateway, process, mock(OrphanChargeNeutralizer.class));
        Payment pastDeadline = pendingCharge(Instant.now().minusSeconds(5));
        when(gateway.cancelPayment("ORD-p1")).thenReturn(new PaymentGatewayStatus(
                "ORD-p1", "p1", new BigDecimal("30.90"), "BRL", PaymentEventType.PAYMENT_CANCELLED));

        reconciliation.reconcile(pastDeadline);

        verify(gateway).cancelPayment("ORD-p1");
        verify(process).execute(eq("p1"), any(PaymentEvent.class));
    }
}
