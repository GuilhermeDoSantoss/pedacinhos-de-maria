package com.pedacinhodemaria.modules.payment.service;

import com.pedacinhodemaria.modules.order.service.ConfirmOrderPaymentUseCase;
import com.pedacinhodemaria.modules.payment.domain.ApplyEventResult;
import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.domain.PaymentEvent;
import com.pedacinhodemaria.modules.payment.domain.PaymentEventType;
import com.pedacinhodemaria.modules.payment.domain.PaymentStatus;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGateway;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayStatus;
import com.pedacinhodemaria.modules.payment.repository.PaymentRepository;
import com.pedacinhodemaria.shared.exception.PaymentConcurrencyException;
import com.pedacinhodemaria.shared.exception.PaymentNotFoundException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ProcessPaymentEventUseCaseTest {

    @Mock private PaymentRepository paymentRepository;
    @Mock private MongoTemplate mongoTemplate;
    @Mock private PaymentGateway paymentGateway;
    @Mock private ConfirmOrderPaymentUseCase confirmOrderPaymentUseCase;

    @InjectMocks
    private ProcessPaymentEventUseCase useCase;

    private Payment pendingPayment() {
        return Payment.builder()
                .paymentId("p1").orderCode("PM-ABCDE").amount(new java.math.BigDecimal("30.90")).providerTransactionId("ORD1")
                .status(PaymentStatus.PENDING).events(new ArrayList<>())
                .createdAt(Instant.now()).updatedAt(Instant.now())
                .build();
    }

    /** A aprovação só é aplicada depois de o provedor confirmá-la (ver ProcessPaymentEventVerificationTest). */
    private void givenProviderApproves() {
        when(paymentGateway.fetchPayment("ORD1")).thenReturn(new PaymentGatewayStatus("ORD1", "p1",
                new java.math.BigDecimal("30.90"), "BRL", PaymentEventType.PAYMENT_APPROVED));
    }

    private PaymentEvent approvedEvent(String id) {
        return PaymentEvent.builder().providerEventId(id).type(PaymentEventType.PAYMENT_APPROVED)
                .occurredAt(Instant.now()).receivedAt(Instant.now()).build();
    }

    @Test
    void throwsPaymentNotFoundExceptionWhenPaymentIdDoesNotExist() {
        when(paymentRepository.findByPaymentId("missing")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> useCase.execute("missing", approvedEvent("e1")))
                .isInstanceOf(PaymentNotFoundException.class);

        verifyNoInteractions(mongoTemplate);
    }

    @Test
    void appliesEventAndPersistsOnFirstAttemptWhenNoConcurrentWrite() {
        Payment payment = pendingPayment();
        givenProviderApproves();
        when(paymentRepository.findByPaymentId("p1")).thenReturn(Optional.of(payment));
        // findAndReplace devolve o objeto substituído (anulável), não Optional —
        // ver javadoc de ProcessPaymentEventUseCase sobre a assinatura real.
        when(mongoTemplate.findAndReplace(any(Query.class), any(Payment.class)))
                .thenReturn(payment);

        ApplyEventResult result = useCase.execute("p1", approvedEvent("e1"));

        assertThat(result).isEqualTo(ApplyEventResult.APPLIED);
        verify(paymentRepository, times(1)).findByPaymentId("p1");
        verify(mongoTemplate, times(1)).findAndReplace(any(Query.class), any(Payment.class));
    }

    @Test
    void retriesWhenConcurrentWriteWinsTheFirstAttempt() {
        Payment firstRead = pendingPayment();
        givenProviderApproves();
        Payment secondRead = pendingPayment(); // simula releitura após a corrida
        when(paymentRepository.findByPaymentId("p1"))
                .thenReturn(Optional.of(firstRead))
                .thenReturn(Optional.of(secondRead));
        when(mongoTemplate.findAndReplace(any(Query.class), any(Payment.class)))
                .thenReturn(null)          // 1ª tentativa: perdeu a corrida (nenhum documento casou a condição)
                .thenReturn(secondRead);   // 2ª tentativa: sucesso

        ApplyEventResult result = useCase.execute("p1", approvedEvent("e2"));

        assertThat(result).isEqualTo(ApplyEventResult.APPLIED);
        verify(paymentRepository, times(2)).findByPaymentId("p1");
        verify(mongoTemplate, times(2)).findAndReplace(any(Query.class), any(Payment.class));
    }

    @Test
    void throwsPaymentConcurrencyExceptionAfterExhaustingRetries() {
        Payment payment = pendingPayment();
        givenProviderApproves();
        when(paymentRepository.findByPaymentId("p1")).thenReturn(Optional.of(payment));
        when(mongoTemplate.findAndReplace(any(Query.class), any(Payment.class)))
                .thenReturn(null); // sempre perde a corrida

        assertThatThrownBy(() -> useCase.execute("p1", approvedEvent("e3")))
                .isInstanceOf(PaymentConcurrencyException.class);

        verify(mongoTemplate, times(3)).findAndReplace(any(Query.class), any(Payment.class));
    }

    @Test
    void duplicateEventStillGoesThroughConditionalPersistence() {
        Payment payment = pendingPayment();
        PaymentEvent event = approvedEvent("e4");
        payment.apply(event); // já processado antes — simula releitura de um Payment já com o evento

        when(paymentRepository.findByPaymentId("p1")).thenReturn(Optional.of(payment));
        when(mongoTemplate.findAndReplace(any(Query.class), any(Payment.class)))
                .thenReturn(payment);

        ApplyEventResult result = useCase.execute("p1", event);

        assertThat(result).isEqualTo(ApplyEventResult.DUPLICATE);
    }
}
