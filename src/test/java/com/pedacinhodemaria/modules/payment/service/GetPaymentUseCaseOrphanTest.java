package com.pedacinhodemaria.modules.payment.service;

import com.pedacinhodemaria.modules.order.service.ConfirmOrderPaymentUseCase;
import com.pedacinhodemaria.modules.payment.domain.InterventionReason;
import com.pedacinhodemaria.modules.payment.domain.OrphanCharge;
import com.pedacinhodemaria.modules.payment.domain.PaymentEventType;
import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.domain.PaymentStatus;
import com.pedacinhodemaria.modules.payment.mapper.PaymentMapper;
import com.pedacinhodemaria.modules.payment.repository.PaymentRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GetPaymentUseCaseOrphanTest {

    @Mock private PaymentRepository paymentRepository;
    @Mock private PaymentMapper paymentMapper;
    @Mock private PaymentReconciliationService reconciliationService;
    @Mock private ConfirmOrderPaymentUseCase confirmOrderPaymentUseCase;

    @InjectMocks
    private GetPaymentUseCase useCase;

    @Test
    void aTerminalAttemptWithAnOpenExtraChargeIsStillReconciledWhenTheCustomerPolls() {
        Payment ended = Payment.builder().paymentId("p1").orderCode("PM-ONL01").status(PaymentStatus.CANCELLED)
                .providerTransactionId("X")
                .orphanCharges(List.of(OrphanCharge.builder().providerTransactionId("Y").build())).build();
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc("PM-ONL01")).thenReturn(List.of(ended));

        useCase.getLatestByOrderCode("PM-ONL01");

        verify(reconciliationService).reconcile(ended);
    }

    @Test
    void aTerminalAttemptWithoutExtraChargesIsNotReconciled() {
        Payment ended = Payment.builder().paymentId("p1").orderCode("PM-ONL01").status(PaymentStatus.CANCELLED).build();
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc("PM-ONL01")).thenReturn(List.of(ended));

        useCase.getLatestByOrderCode("PM-ONL01");

        verifyNoInteractions(reconciliationService);
    }

    @Test
    void aPaidMainChargeStillReleasesTheOrderWhenExtraChargesOrInterventionArePending() {
        Payment paid = Payment.builder().paymentId("p1").orderCode("PM-ONL01").status(PaymentStatus.PAID)
                .providerTransactionId("X").creationAttempts(2)
                .interventionReason(InterventionReason.ORPHAN_CHARGE_APPROVED)
                .orphanCharges(List.of(OrphanCharge.builder().providerTransactionId("Y").build())).build();
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc("PM-ONL01")).thenReturn(List.of(paid));

        useCase.getLatestByOrderCode("PM-ONL01");

        verify(confirmOrderPaymentUseCase).execute("PM-ONL01");
    }

    @Test
    void anApprovedExtraChargeNeverReleasesAnOrderWhoseMainChargeIsNotPaid() {
        Payment expired = Payment.builder().paymentId("p1").orderCode("PM-ONL01").status(PaymentStatus.EXPIRED)
                .providerTransactionId("X").interventionReason(InterventionReason.ORPHAN_CHARGE_APPROVED)
                .orphanCharges(List.of(OrphanCharge.builder().providerTransactionId("Y")
                        .lastKnownState(PaymentEventType.PAYMENT_APPROVED).build())).build();
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc("PM-ONL01")).thenReturn(List.of(expired));

        useCase.getLatestByOrderCode("PM-ONL01");

        verify(confirmOrderPaymentUseCase, never()).execute(anyString());
    }
}
