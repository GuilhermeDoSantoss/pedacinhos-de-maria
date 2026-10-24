package com.pedacinhodemaria.modules.payment.service;

import com.pedacinhodemaria.modules.order.service.ConfirmOrderPaymentUseCase;
import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.domain.PaymentStatus;
import com.pedacinhodemaria.modules.payment.dto.PaymentResponse;
import com.pedacinhodemaria.modules.payment.mapper.PaymentMapper;
import com.pedacinhodemaria.modules.payment.repository.PaymentRepository;
import com.pedacinhodemaria.shared.exception.PaymentNotFoundException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GetPaymentUseCaseRecoveryTest {

    @Mock private PaymentRepository paymentRepository;
    @Mock private PaymentMapper paymentMapper;
    @Mock private PaymentReconciliationService reconciliationService;
    @Mock private ConfirmOrderPaymentUseCase confirmOrderPaymentUseCase;

    @InjectMocks
    private GetPaymentUseCase useCase;

    private Payment payment(PaymentStatus status) {
        return Payment.builder().paymentId("p1").orderCode("PM-ONL01").status(status).build();
    }

    @Test
    void anActivePaymentIsReconciledAndTheRefreshedAttemptIsReturned() {
        Payment pending = payment(PaymentStatus.PENDING);
        Payment refreshed = payment(PaymentStatus.EXPIRED);
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc("PM-ONL01")).thenReturn(List.of(pending), List.of(refreshed));
        when(paymentMapper.toResponse(refreshed)).thenReturn(mock(PaymentResponse.class));

        useCase.getLatestByOrderCode("PM-ONL01");

        verify(reconciliationService).reconcile(pending);
        verify(paymentMapper).toResponse(refreshed);
        verifyNoInteractions(confirmOrderPaymentUseCase);
    }

    @Test
    void aPaidPaymentEnsuresTheOrderIsReleased() {
        Payment paid = payment(PaymentStatus.PAID);
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc("PM-ONL01")).thenReturn(List.of(paid));
        when(paymentMapper.toResponse(any(Payment.class))).thenReturn(mock(PaymentResponse.class));

        useCase.getLatestByOrderCode("PM-ONL01");

        verify(confirmOrderPaymentUseCase).execute("PM-ONL01");
        verifyNoInteractions(reconciliationService);
    }

    @Test
    void aFailedPaymentTriggersNeitherReconciliationNorConfirmation() {
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc("PM-ONL01")).thenReturn(List.of(payment(PaymentStatus.FAILED)));
        when(paymentMapper.toResponse(any(Payment.class))).thenReturn(mock(PaymentResponse.class));

        useCase.getLatestByOrderCode("PM-ONL01");

        verifyNoInteractions(reconciliationService, confirmOrderPaymentUseCase);
    }

    @Test
    void anOrderWithoutPaymentsIsNotFound() {
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc("PM-ONL01")).thenReturn(List.of());

        assertThatThrownBy(() -> useCase.getLatestByOrderCode("PM-ONL01")).isInstanceOf(PaymentNotFoundException.class);
    }
}