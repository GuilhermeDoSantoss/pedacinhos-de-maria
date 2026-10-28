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

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GetPaymentUseCaseTest {

    @Mock private PaymentRepository paymentRepository;
    @Mock private PaymentMapper paymentMapper;
    @Mock private PaymentReconciliationService reconciliationService;
    @Mock private ConfirmOrderPaymentUseCase confirmOrderPaymentUseCase;

    @InjectMocks
    private GetPaymentUseCase useCase;

    @Test
    void returnsTheMostRecentAttemptWhenMultipleExist() {
        Payment older = Payment.builder().paymentId("old").orderCode("PM-ABCDE")
                .status(PaymentStatus.FAILED).createdAt(Instant.now().minusSeconds(60)).build();
        Payment newer = Payment.builder().paymentId("new").orderCode("PM-ABCDE")
                .status(PaymentStatus.PENDING).createdAt(Instant.now()).build();
        // O repositório já devolve ordenado desc por createdAt — o use case
        // confia nessa ordenação (findByOrderCodeOrderByCreatedAtDesc).
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc("PM-ABCDE")).thenReturn(List.of(newer, older));
        when(paymentMapper.toResponse(newer)).thenReturn(mock(PaymentResponse.class));

        useCase.getLatestByOrderCode("PM-ABCDE");

        org.mockito.Mockito.verify(paymentMapper).toResponse(newer);
    }

    @Test
    void throwsPaymentNotFoundExceptionWhenNoAttemptExists() {
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc("PM-ZZZZZ")).thenReturn(List.of());

        assertThatThrownBy(() -> useCase.getLatestByOrderCode("PM-ZZZZZ"))
                .isInstanceOf(PaymentNotFoundException.class);
    }
}
