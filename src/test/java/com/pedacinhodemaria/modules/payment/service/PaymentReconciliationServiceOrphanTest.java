package com.pedacinhodemaria.modules.payment.service;

import com.pedacinhodemaria.modules.payment.domain.OrphanCharge;
import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.domain.PaymentEventType;
import com.pedacinhodemaria.modules.payment.domain.PaymentStatus;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGateway;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PaymentReconciliationServiceOrphanTest {

    @Mock private PaymentGateway paymentGateway;
    @Mock private ProcessPaymentEventUseCase processPaymentEventUseCase;
    @Mock private OrphanChargeNeutralizer orphanChargeNeutralizer;

    @InjectMocks
    private PaymentReconciliationService service;

    private Payment payment(PaymentStatus status, OrphanCharge... orphans) {
        return Payment.builder().paymentId("p1").orderCode("PM-ONL01").status(status).providerTransactionId("X")
                .expiresAt(Instant.now().plusSeconds(120)).orphanCharges(List.of(orphans)).build();
    }

    private OrphanCharge open(String id) {
        return OrphanCharge.builder().providerTransactionId(id).build();
    }

    @Test
    void anExtraChargeIsReconciledEvenWhenTheMainAttemptAlreadyEnded() {
        Payment ended = payment(PaymentStatus.CANCELLED, open("Y"));

        service.reconcile(ended);

        verify(orphanChargeNeutralizer).resolvePending(ended);
        verify(paymentGateway, never()).fetchPayment(anyString());
        verifyNoInteractions(processPaymentEventUseCase);
    }

    @Test
    void theExtraChargeCheckIsRateLimitedPerPaymentLikeTheMainCheck() {
        Payment ended = payment(PaymentStatus.CANCELLED, open("Y"));

        service.reconcile(ended);
        service.reconcile(ended);

        verify(orphanChargeNeutralizer, times(1)).resolvePending(ended);
    }

    @Test
    void anActiveAttemptWithAnExtraChargeReconcilesBoth() {
        Payment active = payment(PaymentStatus.PENDING, open("Y"));
        when(paymentGateway.fetchPayment("X")).thenReturn(
                new PaymentGatewayStatus("X", "p1", BigDecimal.TEN, "BRL", PaymentEventType.PROVIDER_ACCEPTED));

        service.reconcile(active);

        verify(orphanChargeNeutralizer).resolvePending(active);
        verify(paymentGateway).fetchPayment("X");
    }

    @Test
    void anAttemptWithoutExtraChargesNeverTouchesTheNeutralizer() {
        Payment ended = payment(PaymentStatus.CANCELLED);

        service.reconcile(ended);

        verifyNoInteractions(orphanChargeNeutralizer);
        verify(processPaymentEventUseCase, never()).execute(anyString(), any());
    }
}
