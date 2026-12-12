package com.pedacinhodemaria.modules.payment.service;

import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.domain.PaymentEventType;
import com.pedacinhodemaria.modules.payment.domain.PaymentStatus;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGateway;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Uma tentativa ainda sem identificação no provedor não pode ser consultada nem cancelada. */
@ExtendWith(MockitoExtension.class)
class PaymentReconciliationServiceMissingReferenceTest {

    @Mock private PaymentGateway paymentGateway;
    @Mock private ProcessPaymentEventUseCase processPaymentEventUseCase;

    @InjectMocks
    private PaymentReconciliationService service;

    private Payment pendingWithReference(String providerTransactionId, Instant expiresAt) {
        return Payment.builder().paymentId("p1").orderCode("PM-ONL01").status(PaymentStatus.PENDING)
                .providerTransactionId(providerTransactionId).expiresAt(expiresAt).build();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    void anActiveAttemptWithoutProviderReferenceIsNeitherQueriedNorCancelled(String reference) {
        // Prazo já vencido: sem a guarda, a reconciliação tentaria CANCELAR com identificador nulo.
        Payment payment = pendingWithReference(reference, Instant.now().minusSeconds(60));

        service.reconcile(payment);

        verifyNoInteractions(paymentGateway, processPaymentEventUseCase);
    }

    @Test
    void skippingAnAttemptWithoutReferenceDoesNotConsumeTheTenSecondCheckSlot() {
        service.reconcile(pendingWithReference(null, Instant.now().plus(3, ChronoUnit.MINUTES)));

        when(paymentGateway.fetchPayment("ORD-p1")).thenReturn(
                new PaymentGatewayStatus("ORD-p1", "p1", BigDecimal.TEN, "BRL", PaymentEventType.PROVIDER_ACCEPTED));
        service.reconcile(pendingWithReference("ORD-p1", Instant.now().plus(3, ChronoUnit.MINUTES)));

        verify(paymentGateway).fetchPayment("ORD-p1");
    }
}