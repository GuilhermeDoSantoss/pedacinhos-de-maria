package com.pedacinhodemaria.modules.payment.service;

import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.domain.PaymentMode;
import com.pedacinhodemaria.modules.order.repository.OrderRepository;
import com.pedacinhodemaria.modules.payment.domain.InterventionReason;
import com.pedacinhodemaria.modules.payment.domain.OrphanCharge;
import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.domain.PaymentStatus;
import com.pedacinhodemaria.modules.payment.dto.PaymentResponse;
import com.pedacinhodemaria.modules.payment.mapper.PaymentMapper;
import com.pedacinhodemaria.modules.payment.repository.PaymentRepository;
import com.pedacinhodemaria.shared.exception.OrderNotFoundException;
import com.pedacinhodemaria.shared.exception.PaymentNotAllowedException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CreatePaymentUseCaseTest {

    @Mock private OrderRepository orderRepository;
    @Mock private PaymentRepository paymentRepository;
    @Mock private PaymentMapper paymentMapper;
    @Mock private PaymentReconciliationService reconciliationService;
    @Mock private PaymentChargeCreator chargeCreator;

    @InjectMocks
    private CreatePaymentUseCase useCase;

    private Order order;

    @BeforeEach
    void setUp() {
        order = Order.builder()
                .orderCode("PM-ABCDE")
                .paymentMode(PaymentMode.ONLINE)
                .status(OrderStatus.PENDING_PAYMENT)
                .totalPrice(new BigDecimal("30.90"))
                .build();
    }

    private Payment attempt(String paymentId, PaymentStatus status) {
        return Payment.builder().paymentId(paymentId).orderCode("PM-ABCDE").status(status).build();
    }

    @Test
    void throwsOrderNotFoundExceptionWhenOrderCodeDoesNotExist() {
        when(orderRepository.findByOrderCode("PM-ZZZZZ")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> useCase.execute("PM-ZZZZZ")).isInstanceOf(OrderNotFoundException.class);

        verifyNoInteractions(chargeCreator);
    }

    @Test
    void createsNewPaymentWhenNoActiveAttemptExists() {
        Payment created = attempt("new-id", PaymentStatus.PENDING);
        when(orderRepository.findByOrderCode("PM-ABCDE")).thenReturn(Optional.of(order));
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc("PM-ABCDE")).thenReturn(List.of());
        when(chargeCreator.createNew(order)).thenReturn(created);
        when(paymentMapper.toResponse(created)).thenReturn(mock(PaymentResponse.class));

        useCase.execute("PM-ABCDE");

        verify(chargeCreator).createNew(order);
        verify(paymentMapper).toResponse(created);
    }

    @Test
    void returnsExistingActivePaymentInsteadOfCreatingANewOne() {
        Payment active = Payment.builder().paymentId("existing-id").orderCode("PM-ABCDE")
                .status(PaymentStatus.PENDING).providerTransactionId("ORD-1").build();
        when(orderRepository.findByOrderCode("PM-ABCDE")).thenReturn(Optional.of(order));
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc("PM-ABCDE")).thenReturn(List.of(active));
        when(paymentMapper.toResponse(active)).thenReturn(mock(PaymentResponse.class));

        useCase.execute("PM-ABCDE");

        verify(chargeCreator, never()).createNew(any(Order.class));
        verify(chargeCreator, never()).resume(any(Payment.class));
    }

    @Test
    void ignoresTerminalPaymentsWhenCheckingForActiveAttempt() {
        Payment failed = attempt("old-id", PaymentStatus.FAILED);
        Payment created = attempt("new-id", PaymentStatus.PENDING);
        when(orderRepository.findByOrderCode("PM-ABCDE")).thenReturn(Optional.of(order));
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc("PM-ABCDE")).thenReturn(List.of(failed));
        when(chargeCreator.createNew(order)).thenReturn(created);
        when(paymentMapper.toResponse(created)).thenReturn(mock(PaymentResponse.class));

        useCase.execute("PM-ABCDE");

        verify(chargeCreator).createNew(order);
    }

    @Test
    void returnsTheWinningAttemptWhenAConcurrentCreationWonTheReservation() {
        Payment winner = attempt("winner-id", PaymentStatus.PENDING);
        when(orderRepository.findByOrderCode("PM-ABCDE")).thenReturn(Optional.of(order));
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc("PM-ABCDE")).thenReturn(List.of());
        when(chargeCreator.createNew(order)).thenReturn(winner);
        when(paymentMapper.toResponse(winner)).thenReturn(mock(PaymentResponse.class));

        useCase.execute("PM-ABCDE");

        verify(paymentMapper).toResponse(winner);
    }

    @Test
    void anUnresolvedReservationIsResumedAndNeverReplacedByAnotherAttempt() {
        Payment reservation = attempt("reserved-id", PaymentStatus.CREATED);
        Payment resumed = attempt("reserved-id", PaymentStatus.PENDING);
        when(orderRepository.findByOrderCode("PM-ABCDE")).thenReturn(Optional.of(order));
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc("PM-ABCDE")).thenReturn(List.of(reservation));
        when(chargeCreator.resume(reservation)).thenReturn(resumed);
        when(paymentMapper.toResponse(resumed)).thenReturn(mock(PaymentResponse.class));

        useCase.execute("PM-ABCDE");

        verify(chargeCreator).resume(reservation);
        verify(chargeCreator, never()).createNew(any(Order.class));
        verifyNoInteractions(reconciliationService);
    }

    @Test
    void anAttemptWithAnOpenExtraChargeBlocksANewChargeEvenWhenItIsTerminal() {
        Payment ended = Payment.builder().paymentId("p1").orderCode("PM-ABCDE").status(PaymentStatus.CANCELLED)
                .providerTransactionId("X")
                .orphanCharges(List.of(OrphanCharge.builder().providerTransactionId("Y").build())).build();
        when(orderRepository.findByOrderCode("PM-ABCDE")).thenReturn(Optional.of(order));
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc("PM-ABCDE")).thenReturn(List.of(ended));

        assertThatThrownBy(() -> useCase.execute("PM-ABCDE")).isInstanceOf(PaymentNotAllowedException.class);

        verify(reconciliationService).reconcile(ended);
        verify(chargeCreator, never()).createNew(any(Order.class));
    }

    @Test
    void anAttemptWithAPendingInterventionBlocksANewCharge() {
        Payment flagged = Payment.builder().paymentId("p1").orderCode("PM-ABCDE").status(PaymentStatus.EXPIRED)
                .interventionReason(InterventionReason.ORPHAN_CHARGE_APPROVED).build();
        when(orderRepository.findByOrderCode("PM-ABCDE")).thenReturn(Optional.of(order));
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc("PM-ABCDE")).thenReturn(List.of(flagged));

        assertThatThrownBy(() -> useCase.execute("PM-ABCDE")).isInstanceOf(PaymentNotAllowedException.class);

        verify(chargeCreator, never()).createNew(any(Order.class));
    }

    @Test
    void anExtraChargeThatReconciliationConfirmedAsEndedNoLongerBlocks() {
        Payment blocked = Payment.builder().paymentId("p1").orderCode("PM-ABCDE").status(PaymentStatus.CANCELLED)
                .providerTransactionId("X")
                .orphanCharges(List.of(OrphanCharge.builder().providerTransactionId("Y").build())).build();
        Payment settled = Payment.builder().paymentId("p1").orderCode("PM-ABCDE").status(PaymentStatus.CANCELLED)
                .providerTransactionId("X")
                .orphanCharges(List.of(OrphanCharge.builder().providerTransactionId("Y")
                        .lastKnownState(com.pedacinhodemaria.modules.payment.domain.PaymentEventType.PAYMENT_CANCELLED).build()))
                .build();
        Payment created = attempt("new-id", PaymentStatus.PENDING);
        when(orderRepository.findByOrderCode("PM-ABCDE")).thenReturn(Optional.of(order));
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc("PM-ABCDE"))
                .thenReturn(List.of(blocked), List.of(settled));
        when(chargeCreator.createNew(order)).thenReturn(created);
        when(paymentMapper.toResponse(created)).thenReturn(mock(PaymentResponse.class));

        useCase.execute("PM-ABCDE");

        verify(chargeCreator).createNew(order);
    }

    @Test
    void anEndedAttemptThatNeededMoreThanOneProviderCallBlocksANewChargeUntilReviewed() {
        Payment ended = Payment.builder().paymentId("p1").orderCode("PM-ABCDE").status(PaymentStatus.EXPIRED)
                .providerTransactionId("X").creationAttempts(2).build();
        when(orderRepository.findByOrderCode("PM-ABCDE")).thenReturn(Optional.of(order));
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc("PM-ABCDE")).thenReturn(List.of(ended));

        assertThatThrownBy(() -> useCase.execute("PM-ABCDE")).isInstanceOf(PaymentNotAllowedException.class);

        verify(chargeCreator, never()).createNew(any(Order.class));
    }

    @Test
    void aPaidAttemptIsReturnedEvenWhenAnotherAttemptHasAPendingInterventionOrExtraCharge() {
        Payment paid = Payment.builder().paymentId("p1").orderCode("PM-ABCDE").status(PaymentStatus.PAID)
                .providerTransactionId("X").interventionReason(InterventionReason.ORPHAN_CHARGE_APPROVED).build();
        when(orderRepository.findByOrderCode("PM-ABCDE")).thenReturn(Optional.of(order));
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc("PM-ABCDE")).thenReturn(List.of(paid));
        when(paymentMapper.toResponse(paid)).thenReturn(mock(PaymentResponse.class));

        useCase.execute("PM-ABCDE");

        verify(paymentMapper).toResponse(paid);
        verify(chargeCreator, never()).createNew(any(Order.class));
        verify(chargeCreator, never()).resume(any(Payment.class));
    }
}
