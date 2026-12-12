package com.pedacinhodemaria.modules.payment.ops;

import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.repository.PaymentReservationRepository;
import com.pedacinhodemaria.modules.payment.service.ResolveAmbiguousReservationUseCase;
import com.pedacinhodemaria.shared.exception.PaymentNotAllowedException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PaymentOperationsRunnerTest {

    private PaymentReservationRepository reservations;
    private ResolveAmbiguousReservationUseCase resolver;
    private PaymentOperationsRunner runner;
    private Payment payment;

    @BeforeEach
    void setUp() {
        reservations = mock(PaymentReservationRepository.class);
        resolver = mock(ResolveAmbiguousReservationUseCase.class);
        runner = new PaymentOperationsRunner(reservations, resolver, mock(ConfigurableApplicationContext.class));
        payment = Payment.reserve("p1", "PM-ONL01", new BigDecimal("30.90"), "MERCADOPAGO", Instant.parse("2026-10-31T12:00:00Z"));
    }

    @Test
    void inspectOnlyReadsAndNeverCallsTheResolver() {
        when(reservations.findByPaymentId("p1")).thenReturn(Optional.of(payment));

        assertThat(runner.execute("inspect", "p1", null, null, null)).isZero();

        verifyNoInteractions(resolver);
        verify(reservations, never()).mutate(anyString(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void inspectOfAnUnknownPaymentFails() {
        when(reservations.findByPaymentId("p1")).thenReturn(Optional.empty());

        assertThat(runner.execute("inspect", "p1", null, null, null)).isEqualTo(1);
    }

    @Test
    void adoptCloseAndAcknowledgeDelegateToTheUseCaseWithTheirEvidence() {
        when(resolver.adoptProviderCharge("p1", "ORD-1")).thenReturn(payment);
        when(resolver.confirmNoChargeExists("p1", "protocolo")).thenReturn(payment);
        when(resolver.acknowledgeReview("p1", "revisao")).thenReturn(payment);

        assertThat(runner.execute("adopt", "p1", "ORD-1", null, "ESCREVER")).isZero();
        assertThat(runner.execute("close", "p1", null, "protocolo", "ESCREVER")).isZero();
        assertThat(runner.execute("acknowledge", "p1", null, "revisao", "ESCREVER")).isZero();

        verify(resolver).adoptProviderCharge("p1", "ORD-1");
        verify(resolver).confirmNoChargeExists("p1", "protocolo");
        verify(resolver).acknowledgeReview("p1", "revisao");
    }

    @Test
    void missingArgumentsOrUnknownActionsAreUsageErrorsAndChangeNothing() {
        assertThat(runner.execute(null, "p1", null, null, null)).isEqualTo(2);
        assertThat(runner.execute("inspect", " ", null, null, null)).isEqualTo(2);
        assertThat(runner.execute("adopt", "p1", null, null, "ESCREVER")).isEqualTo(2);
        assertThat(runner.execute("close", "p1", null, " ", "ESCREVER")).isEqualTo(2);
        assertThat(runner.execute("acknowledge", "p1", null, null, "ESCREVER")).isEqualTo(2);
        assertThat(runner.execute("apagar", "p1", null, null, "ESCREVER")).isEqualTo(2);

        verifyNoInteractions(resolver, reservations);
    }

    @Test
    void aRefusedActionReturnsFailureInsteadOfThrowing() {
        when(resolver.adoptProviderCharge("p1", "ORD-1")).thenThrow(new PaymentNotAllowedException("recusado"));

        assertThat(runner.execute("adopt", "p1", "ORD-1", null, "ESCREVER")).isEqualTo(1);
    }

    @Test
    void theSummaryNeverContainsQrCodesOrCopyAndPaste() {
        Payment withPix = payment.toBuilder().qrCode("SEGREDO-QR").copyPaste("SEGREDO-COPIA").build();

        List<String> lines = PaymentOperationsRunner.describe(withPix);

        assertThat(String.join("\n", lines)).doesNotContain("SEGREDO");
    }

    @Test
    void everyWritingActionIsRefusedWithoutTheExplicitConfirmationAndTouchesNothing() {
        assertThat(runner.execute("adopt", "p1", "ORD-1", null, null)).isEqualTo(2);
        assertThat(runner.execute("close", "p1", null, "protocolo", "sim")).isEqualTo(2);
        assertThat(runner.execute("acknowledge", "p1", null, "revisao", "")).isEqualTo(2);

        verifyNoInteractions(resolver, reservations);
    }
}
