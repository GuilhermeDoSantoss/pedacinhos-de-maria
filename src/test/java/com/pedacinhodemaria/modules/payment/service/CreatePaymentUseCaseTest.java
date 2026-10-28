package com.pedacinhodemaria.modules.payment.service;

import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.domain.PaymentMode;
import com.pedacinhodemaria.modules.order.repository.OrderRepository;
import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.domain.PaymentStatus;
import com.pedacinhodemaria.modules.payment.dto.PaymentResponse;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGateway;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayResponse;
import com.pedacinhodemaria.modules.payment.mapper.PaymentMapper;
import com.pedacinhodemaria.modules.payment.repository.PaymentRepository;
import com.pedacinhodemaria.shared.exception.OrderNotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class CreatePaymentUseCaseTest {

    @Mock private OrderRepository orderRepository;
    @Mock private PaymentRepository paymentRepository;
    @Mock private PaymentGateway paymentGateway;
    @Mock private PaymentMapper paymentMapper;
    @Mock private PaymentReconciliationService reconciliationService;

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

    @Test
    void throwsOrderNotFoundExceptionWhenOrderCodeDoesNotExist() {
        when(orderRepository.findByOrderCode("PM-ZZZZZ")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> useCase.execute("PM-ZZZZZ"))
                .isInstanceOf(OrderNotFoundException.class);

        verifyNoInteractions(paymentGateway);
    }

    @Test
    void createsNewPaymentWhenNoActiveAttemptExists() {
        when(orderRepository.findByOrderCode("PM-ABCDE")).thenReturn(Optional.of(order));
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc("PM-ABCDE")).thenReturn(List.of());
        when(paymentGateway.createPayment(any())).thenReturn(
                new PaymentGatewayResponse("FAKE-TX-1", "qr", "copy", Instant.now().plusSeconds(1800)));
        when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));
        when(paymentMapper.toResponse(any(Payment.class))).thenReturn(mock(PaymentResponse.class));

        useCase.execute("PM-ABCDE");

        ArgumentCaptor<Payment> captor = ArgumentCaptor.forClass(Payment.class);
        verify(paymentRepository).save(captor.capture());
        Payment saved = captor.getValue();
        assertThat(saved.getOrderCode()).isEqualTo("PM-ABCDE");
        assertThat(saved.getAmount()).isEqualByComparingTo(new BigDecimal("30.90"));
        assertThat(saved.getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(saved.getProviderTransactionId()).isEqualTo("FAKE-TX-1");
        assertThat(saved.getPaymentId()).isNotBlank();
    }

    @Test
    void returnsExistingActivePaymentInsteadOfCreatingANewOne() {
        Payment activePayment = Payment.builder()
                .paymentId("existing-id").orderCode("PM-ABCDE").status(PaymentStatus.PENDING).build();
        when(orderRepository.findByOrderCode("PM-ABCDE")).thenReturn(Optional.of(order));
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc("PM-ABCDE")).thenReturn(List.of(activePayment));
        when(paymentMapper.toResponse(activePayment)).thenReturn(mock(PaymentResponse.class));

        useCase.execute("PM-ABCDE");

        verify(paymentRepository, never()).save(any());
        verifyNoInteractions(paymentGateway);
    }

    @Test
    void ignoresTerminalPaymentsWhenCheckingForActiveAttempt() {
        Payment failedPayment = Payment.builder()
                .paymentId("old-id").orderCode("PM-ABCDE").status(PaymentStatus.FAILED).build();
        when(orderRepository.findByOrderCode("PM-ABCDE")).thenReturn(Optional.of(order));
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc("PM-ABCDE")).thenReturn(List.of(failedPayment));
        when(paymentGateway.createPayment(any())).thenReturn(
                new PaymentGatewayResponse("FAKE-TX-2", "qr", "copy", Instant.now().plusSeconds(1800)));
        when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));
        when(paymentMapper.toResponse(any(Payment.class))).thenReturn(mock(PaymentResponse.class));

        useCase.execute("PM-ABCDE");

        verify(paymentRepository).save(any(Payment.class));
    }

    @Test
    void recoversFromConcurrentCreationRaceByReturningTheWinningAttempt() {
        Payment concurrentWinner = Payment.builder()
                .paymentId("winner-id").orderCode("PM-ABCDE").status(PaymentStatus.PENDING).build();
        when(orderRepository.findByOrderCode("PM-ABCDE")).thenReturn(Optional.of(order));
        // Primeira checagem: nenhum ativo (janela de corrida)
        // Segunda checagem (após DuplicateKeyException): o vencedor da corrida
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc("PM-ABCDE"))
                .thenReturn(List.of())
                .thenReturn(List.of(concurrentWinner));
        when(paymentGateway.createPayment(any())).thenReturn(
                new PaymentGatewayResponse("FAKE-TX-3", "qr", "copy", Instant.now().plusSeconds(1800)));
        when(paymentRepository.save(any(Payment.class))).thenThrow(new DuplicateKeyException("order_code_active_unique"));
        when(paymentMapper.toResponse(concurrentWinner)).thenReturn(mock(PaymentResponse.class));

        useCase.execute("PM-ABCDE");

        verify(paymentMapper).toResponse(concurrentWinner);
    }
}
