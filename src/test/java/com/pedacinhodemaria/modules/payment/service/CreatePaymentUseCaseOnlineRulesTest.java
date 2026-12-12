package com.pedacinhodemaria.modules.payment.service;

import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.domain.PaymentMode;
import com.pedacinhodemaria.modules.order.repository.OrderRepository;
import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.domain.PaymentStatus;
import com.pedacinhodemaria.modules.payment.dto.PaymentResponse;
import com.pedacinhodemaria.modules.payment.mapper.PaymentMapper;
import com.pedacinhodemaria.modules.payment.repository.PaymentRepository;
import com.pedacinhodemaria.shared.exception.OrderNotFoundException;
import com.pedacinhodemaria.shared.exception.PaymentNotAllowedException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CreatePaymentUseCaseOnlineRulesTest {

    private static final String ORDER_CODE = "PM-ONL01";

    @Mock private OrderRepository orderRepository;
    @Mock private PaymentRepository paymentRepository;
    @Mock private PaymentMapper paymentMapper;
    @Mock private PaymentReconciliationService reconciliationService;
    @Mock private PaymentChargeCreator chargeCreator;

    @InjectMocks
    private CreatePaymentUseCase useCase;

    private void givenOrder(PaymentMode mode, OrderStatus status) {
        when(orderRepository.findByOrderCode(ORDER_CODE)).thenReturn(Optional.of(Order.builder().orderCode(ORDER_CODE)
                .paymentMode(mode).status(status).totalPrice(new BigDecimal("30.90")).build()));
    }

    private Payment attempt(PaymentStatus status) {
        return Payment.builder().paymentId("p-old").orderCode(ORDER_CODE).status(status).build();
    }

    private void givenAttempts(Payment... attempts) {
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc(ORDER_CODE)).thenReturn(List.of(attempts));
    }

    @Test
    void unknownOrderIsRejected() {
        when(orderRepository.findByOrderCode(ORDER_CODE)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> useCase.execute(ORDER_CODE)).isInstanceOf(OrderNotFoundException.class);
    }

    @Test
    void counterOrderNeverGetsAnOnlineCharge() {
        givenOrder(PaymentMode.AT_COUNTER, OrderStatus.RECEIVED);

        assertThatThrownBy(() -> useCase.execute(ORDER_CODE)).isInstanceOf(PaymentNotAllowedException.class);

        verifyNoInteractions(chargeCreator, paymentRepository);
    }

    @Test
    void onlineOrderWaitingForPaymentGetsAChargeBuiltFromTheBackendOrderAmount() {
        Payment created = attempt(PaymentStatus.PENDING);
        givenOrder(PaymentMode.ONLINE, OrderStatus.PENDING_PAYMENT);
        givenAttempts();
        when(chargeCreator.createNew(any(Order.class))).thenReturn(created);
        when(paymentMapper.toResponse(created)).thenReturn(mock(PaymentResponse.class));

        useCase.execute(ORDER_CODE);

        ArgumentCaptor<Order> forCharge = ArgumentCaptor.forClass(Order.class);
        verify(chargeCreator).createNew(forCharge.capture());
        assertThat(forCharge.getValue().getTotalPrice()).isEqualByComparingTo("30.90");
        assertThat(forCharge.getValue().getOrderCode()).isEqualTo(ORDER_CODE);
    }

    @Test
    void anActivePaymentIsReconciledAndReturnedWithoutCreatingAnotherCharge() {
        Payment active = attempt(PaymentStatus.PENDING);
        givenOrder(PaymentMode.ONLINE, OrderStatus.PENDING_PAYMENT);
        givenAttempts(active);
        when(paymentMapper.toResponse(active)).thenReturn(mock(PaymentResponse.class));

        useCase.execute(ORDER_CODE);

        verify(reconciliationService).reconcile(active);
        verify(chargeCreator, never()).createNew(any(Order.class));
    }

    @Test
    void aPaidPaymentIsReturnedEvenAfterTheOrderWasAlreadyReleased() {
        Payment paid = attempt(PaymentStatus.PAID);
        givenOrder(PaymentMode.ONLINE, OrderStatus.RECEIVED);
        givenAttempts(paid);
        when(paymentMapper.toResponse(paid)).thenReturn(mock(PaymentResponse.class));

        assertThat(useCase.execute(ORDER_CODE)).isNotNull();

        verify(chargeCreator, never()).createNew(any(Order.class));
    }

    @Test
    void anExpiredAttemptAllowsANewChargeWhileTheOrderIsStillPending() {
        Payment created = Payment.builder().paymentId("p-new").orderCode(ORDER_CODE).status(PaymentStatus.PENDING).build();
        givenOrder(PaymentMode.ONLINE, OrderStatus.PENDING_PAYMENT);
        givenAttempts(attempt(PaymentStatus.EXPIRED));
        when(chargeCreator.createNew(any(Order.class))).thenReturn(created);
        when(paymentMapper.toResponse(created)).thenReturn(mock(PaymentResponse.class));

        useCase.execute(ORDER_CODE);

        verify(chargeCreator).createNew(any(Order.class));
    }

    @Test
    void anOrderThatIsNoLongerWaitingForPaymentAndHasNoPaidChargeIsRejected() {
        givenOrder(PaymentMode.ONLINE, OrderStatus.CANCELLED);
        givenAttempts(attempt(PaymentStatus.EXPIRED));

        assertThatThrownBy(() -> useCase.execute(ORDER_CODE)).isInstanceOf(PaymentNotAllowedException.class);

        verify(chargeCreator, never()).createNew(any(Order.class));
    }
}
