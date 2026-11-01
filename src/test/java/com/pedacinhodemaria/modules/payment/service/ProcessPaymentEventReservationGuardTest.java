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
import com.pedacinhodemaria.shared.exception.PaymentVerificationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Guarda contra eventos que chegam antes de a reserva ser concluída, e versão (revision) nas escritas. */
@ExtendWith(MockitoExtension.class)
class ProcessPaymentEventReservationGuardTest {

    private static final Instant NOW = Instant.parse("2026-10-31T12:00:00Z");

    @Mock private PaymentRepository paymentRepository;
    @Mock private MongoTemplate mongoTemplate;
    @Mock private PaymentGateway paymentGateway;
    @Mock private ConfirmOrderPaymentUseCase confirmOrderPaymentUseCase;

    @InjectMocks
    private ProcessPaymentEventUseCase useCase;

    private PaymentEvent event(PaymentEventType type) {
        return PaymentEvent.builder().providerEventId("ORD1:" + type).type(type).occurredAt(NOW).receivedAt(NOW).build();
    }

    @ParameterizedTest
    @EnumSource(PaymentEventType.class)
    void anyEventForAReservationWithoutAChargeIsRejectedWithoutTouchingTheProviderOrTheDatabase(PaymentEventType type) {
        Payment reserved = Payment.reserve("p1", "PM-ONL01", new BigDecimal("30.90"), "SANDBOX", NOW);
        when(paymentRepository.findByPaymentId("p1")).thenReturn(Optional.of(reserved));

        assertThatThrownBy(() -> useCase.execute("p1", event(type))).isInstanceOf(PaymentVerificationException.class);

        verifyNoInteractions(paymentGateway, mongoTemplate, confirmOrderPaymentUseCase);
        assertThat(reserved.getStatus()).isEqualTo(PaymentStatus.CREATED);
        assertThat(reserved.getEvents()).isEmpty();
    }

    @Test
    void theReplaceIsConditionalOnTheRevisionReadWithThePayment() {
        Payment pending = Payment.builder().paymentId("p1").orderCode("PM-ONL01").amount(new BigDecimal("30.90"))
                .status(PaymentStatus.PENDING).providerTransactionId("ORD1").events(new ArrayList<>()).revision(7L).build();
        when(paymentRepository.findByPaymentId("p1")).thenReturn(Optional.of(pending));
        when(paymentGateway.fetchPayment("ORD1")).thenReturn(
                new PaymentGatewayStatus("ORD1", "p1", new BigDecimal("30.90"), "BRL", PaymentEventType.PAYMENT_APPROVED));
        when(mongoTemplate.findAndReplace(any(Query.class), any(Payment.class))).thenAnswer(inv -> inv.getArgument(1));

        ApplyEventResult result = useCase.execute("p1", event(PaymentEventType.PAYMENT_APPROVED));

        assertThat(result).isEqualTo(ApplyEventResult.APPLIED);
        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        verify(mongoTemplate).findAndReplace(query.capture(), any(Payment.class));
        assertThat(String.valueOf(query.getValue().getQueryObject())).contains("revision=7");
        assertThat(pending.getRevision()).isEqualTo(8L);
    }

    @Test
    void aVerifiedPaidMainChargeStillReleasesTheOrderEvenWithExtraChargesInterventionAndReviewPending() {
        Payment pending = Payment.builder().paymentId("p1").orderCode("PM-ONL01").amount(new BigDecimal("30.90"))
                .status(PaymentStatus.PENDING).providerTransactionId("ORD1").events(new ArrayList<>())
                .creationAttempts(2).executionUnaccounted(true)
                .orphanCharges(new ArrayList<>(java.util.List.of(
                        com.pedacinhodemaria.modules.payment.domain.OrphanCharge.builder().providerTransactionId("Y").build())))
                .interventionReason(com.pedacinhodemaria.modules.payment.domain.InterventionReason.ORPHAN_CHARGE_CANCEL_UNCONFIRMED)
                .build();
        when(paymentRepository.findByPaymentId("p1")).thenReturn(Optional.of(pending));
        when(paymentGateway.fetchPayment("ORD1")).thenReturn(
                new PaymentGatewayStatus("ORD1", "p1", new BigDecimal("30.90"), "BRL", PaymentEventType.PAYMENT_APPROVED));
        when(mongoTemplate.findAndReplace(any(Query.class), any(Payment.class))).thenAnswer(inv -> inv.getArgument(1));

        useCase.execute("p1", event(PaymentEventType.PAYMENT_APPROVED));

        // POLÍTICA: o que bloqueia uma NOVA tentativa nunca impede liberar um pedido cuja cobrança principal foi paga.
        assertThat(pending.getStatus()).isEqualTo(PaymentStatus.PAID);
        assertThat(pending.blocksNewAttempt()).isTrue();
        verify(confirmOrderPaymentUseCase).execute("PM-ONL01");
    }

    @Test
    void aPaidMainChargeMarkedReviewRequiredStillDoesNotReleaseTheOrder() {
        Payment ended = Payment.builder().paymentId("p1").orderCode("PM-ONL01").amount(new BigDecimal("30.90"))
                .status(PaymentStatus.CANCELLED).providerTransactionId("ORD1").events(new ArrayList<>()).build();
        when(paymentRepository.findByPaymentId("p1")).thenReturn(Optional.of(ended));
        when(paymentGateway.fetchPayment("ORD1")).thenReturn(
                new PaymentGatewayStatus("ORD1", "p1", new BigDecimal("30.90"), "BRL", PaymentEventType.PAYMENT_APPROVED));
        when(mongoTemplate.findAndReplace(any(Query.class), any(Payment.class))).thenAnswer(inv -> inv.getArgument(1));

        useCase.execute("p1", event(PaymentEventType.PAYMENT_APPROVED));

        assertThat(ended.isReviewRequired()).isTrue();
        org.mockito.Mockito.verifyNoInteractions(confirmOrderPaymentUseCase);
    }
}
