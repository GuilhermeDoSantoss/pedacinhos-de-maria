package com.pedacinhodemaria.modules.payment.service;

import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.domain.PaymentMode;
import com.pedacinhodemaria.modules.order.repository.OrderRepository;
import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.domain.PaymentStatus;
import com.pedacinhodemaria.modules.payment.dto.PaymentResponse;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGateway;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayRequest;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayResponse;
import com.pedacinhodemaria.modules.payment.mapper.PaymentMapper;
import com.pedacinhodemaria.modules.payment.repository.PaymentRepository;
import com.pedacinhodemaria.shared.exception.PaymentNotAllowedException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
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

/** Regras de elegibilidade da cobrança online: quem pode (e quem nunca pode) receber uma cobrança PIX. */
@ExtendWith(MockitoExtension.class)
class CreatePaymentUseCaseEligibilityTest {

    private static final String ORDER_CODE = "PM-ELG01";

    @Mock private OrderRepository orderRepository;
    @Mock private PaymentRepository paymentRepository;
    @Mock private PaymentGateway paymentGateway;
    @Mock private PaymentMapper paymentMapper;
    @Mock private PaymentReconciliationService reconciliationService;

    @InjectMocks
    private CreatePaymentUseCase useCase;

    private void givenOrder(PaymentMode mode, OrderStatus status) {
        when(orderRepository.findByOrderCode(ORDER_CODE)).thenReturn(Optional.of(Order.builder().orderCode(ORDER_CODE)
                .paymentMode(mode).status(status).totalPrice(new BigDecimal("30.90")).build()));
    }

    private Payment attempt(String paymentId, PaymentStatus status) {
        return Payment.builder().paymentId(paymentId).orderCode(ORDER_CODE).status(status).build();
    }

    @Test
    void anOrderWithoutPaymentModeIsTreatedAsCounterAndRejected() {
        when(orderRepository.findByOrderCode(ORDER_CODE)).thenReturn(Optional.of(Order.builder().orderCode(ORDER_CODE)
                .status(OrderStatus.RECEIVED).totalPrice(new BigDecimal("30.90")).build()));

        assertThatThrownBy(() -> useCase.execute(ORDER_CODE)).isInstanceOf(PaymentNotAllowedException.class);

        verifyNoInteractions(paymentRepository, paymentGateway, reconciliationService);
    }

    @Test
    void aCounterOrderIsRejectedWithConflictAndAMessageForTheCustomer() {
        givenOrder(PaymentMode.AT_COUNTER, OrderStatus.RECEIVED);

        assertThatThrownBy(() -> useCase.execute(ORDER_CODE))
                .isInstanceOfSatisfying(PaymentNotAllowedException.class, ex -> {
                    assertThat(ex.getHttpStatus()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(ex.getMessage()).contains("balcão");
                });

        verifyNoInteractions(paymentRepository, paymentGateway, reconciliationService);
    }

    @ParameterizedTest
    @EnumSource(value = OrderStatus.class, names = "PENDING_PAYMENT", mode = EnumSource.Mode.EXCLUDE)
    void anOnlineOrderThatIsNoLongerWaitingForPaymentIsRejected(OrderStatus status) {
        givenOrder(PaymentMode.ONLINE, status);
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc(ORDER_CODE)).thenReturn(List.of());

        assertThatThrownBy(() -> useCase.execute(ORDER_CODE)).isInstanceOf(PaymentNotAllowedException.class);

        verifyNoInteractions(paymentGateway, reconciliationService);
        verify(paymentRepository, never()).save(any(Payment.class));
    }

    @Test
    void aPaidAttemptOlderThanTheLatestOneIsReturnedInsteadOfCreatingAnotherCharge() {
        Payment latestExpired = attempt("p-new", PaymentStatus.EXPIRED);
        Payment olderPaid = attempt("p-old", PaymentStatus.PAID);
        givenOrder(PaymentMode.ONLINE, OrderStatus.PENDING_PAYMENT);
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc(ORDER_CODE)).thenReturn(List.of(latestExpired, olderPaid));
        when(paymentMapper.toResponse(olderPaid)).thenReturn(mock(PaymentResponse.class));

        assertThat(useCase.execute(ORDER_CODE)).isNotNull();

        verify(paymentMapper).toResponse(olderPaid);
        verifyNoInteractions(paymentGateway, reconciliationService);
        verify(paymentRepository, never()).save(any(Payment.class));
    }

    @Test
    void aRefundedAttemptBlocksAutomaticCharges() {
        givenOrder(PaymentMode.ONLINE, OrderStatus.PENDING_PAYMENT);
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc(ORDER_CODE))
                .thenReturn(List.of(attempt("p-refunded", PaymentStatus.REFUNDED)));

        assertThatThrownBy(() -> useCase.execute(ORDER_CODE))
                .isInstanceOfSatisfying(PaymentNotAllowedException.class,
                        ex -> assertThat(ex.getHttpStatus()).isEqualTo(HttpStatus.CONFLICT));

        verifyNoInteractions(paymentGateway, reconciliationService);
        verify(paymentRepository, never()).save(any(Payment.class));
    }

    @Test
    void aPaymentConfirmedDuringReconciliationIsReturnedAndNoNewChargeIsCreated() {
        Payment pending = attempt("p1", PaymentStatus.PENDING);
        Payment paid = attempt("p1", PaymentStatus.PAID);
        givenOrder(PaymentMode.ONLINE, OrderStatus.PENDING_PAYMENT);
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc(ORDER_CODE))
                .thenReturn(List.of(pending), List.of(paid));
        when(paymentMapper.toResponse(paid)).thenReturn(mock(PaymentResponse.class));

        useCase.execute(ORDER_CODE);

        verify(reconciliationService).reconcile(pending);
        verify(paymentMapper).toResponse(paid);
        verifyNoInteractions(paymentGateway);
        verify(paymentRepository, never()).save(any(Payment.class));
    }

    @Test
    void anAttemptTheProviderConfirmedAsFinishedAllowsANewChargeWhileTheOrderIsStillPending() {
        Payment pending = attempt("p1", PaymentStatus.PENDING);
        Payment cancelled = attempt("p1", PaymentStatus.CANCELLED);
        givenOrder(PaymentMode.ONLINE, OrderStatus.PENDING_PAYMENT);
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc(ORDER_CODE))
                .thenReturn(List.of(pending), List.of(cancelled));
        when(paymentGateway.createPayment(any(PaymentGatewayRequest.class))).thenReturn(
                new PaymentGatewayResponse("ORD-NEW", "qr", "copy", Instant.now().plus(30, ChronoUnit.MINUTES)));
        when(paymentGateway.providerName()).thenReturn("SANDBOX");
        when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));
        when(paymentMapper.toResponse(any(Payment.class))).thenReturn(mock(PaymentResponse.class));

        useCase.execute(ORDER_CODE);

        verify(reconciliationService).reconcile(pending);
        verify(paymentGateway).createPayment(any(PaymentGatewayRequest.class));
        verify(paymentRepository).save(any(Payment.class));
    }
}