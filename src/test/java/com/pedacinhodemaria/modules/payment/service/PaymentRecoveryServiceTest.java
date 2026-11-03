package com.pedacinhodemaria.modules.payment.service;

import com.pedacinhodemaria.modules.order.service.ConfirmOrderPaymentUseCase;
import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.domain.PaymentStatus;
import com.pedacinhodemaria.modules.payment.repository.PaymentRecoveryRepository;
import com.pedacinhodemaria.modules.payment.support.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PaymentRecoveryServiceTest {

    private static final Instant T0 = Instant.parse("2026-11-02T12:00:00Z");

    @Mock private PaymentRecoveryRepository repository;
    @Mock private PaymentReconciliationService reconciliationService;
    @Mock private ConfirmOrderPaymentUseCase confirmOrderPaymentUseCase;

    private PaymentRecoveryService service;

    @BeforeEach
    void setUp() {
        service = new PaymentRecoveryService(repository, reconciliationService, confirmOrderPaymentUseCase, new MutableClock(T0));
    }

    private Payment payment(String id, String orderCode, PaymentStatus status) {
        return Payment.builder().paymentId(id).orderCode(orderCode).status(status).providerTransactionId("ORD-" + id).build();
    }

    @Test
    void aPendingChargeIsReconciledWithoutAnyoneOpeningTheApp() {
        Payment pending = payment("p1", "PM-1", PaymentStatus.PENDING);
        when(repository.findPendingForRecovery(any(Instant.class), anyInt())).thenReturn(List.of(pending));
        when(repository.findPaidForOrderHealing(any(Instant.class), anyInt())).thenReturn(List.of());

        PaymentRecoveryService.Report report = service.recover(Duration.ofHours(72), Duration.ofHours(2), 50);

        verify(reconciliationService).reconcile(pending);
        assertThat(report.pendingChecked()).isEqualTo(1);
        assertThat(report.pendingFailed()).isZero();
        verifyNoInteractions(confirmOrderPaymentUseCase);
    }

    @Test
    void theLookbackWindowsAndBatchSizeAreAppliedFromTheClock() {
        when(repository.findPendingForRecovery(any(Instant.class), anyInt())).thenReturn(List.of());
        when(repository.findPaidForOrderHealing(any(Instant.class), anyInt())).thenReturn(List.of());

        service.recover(Duration.ofHours(72), Duration.ofHours(2), 25);

        ArgumentCaptor<Instant> pendingFrom = ArgumentCaptor.forClass(Instant.class);
        ArgumentCaptor<Instant> paidFrom = ArgumentCaptor.forClass(Instant.class);
        verify(repository).findPendingForRecovery(pendingFrom.capture(), org.mockito.ArgumentMatchers.eq(25));
        verify(repository).findPaidForOrderHealing(paidFrom.capture(), org.mockito.ArgumentMatchers.eq(25));
        assertThat(pendingFrom.getValue()).isEqualTo(T0.minus(Duration.ofHours(72)));
        assertThat(paidFrom.getValue()).isEqualTo(T0.minus(Duration.ofHours(2)));
    }

    @Test
    void aFailureOnOneChargeNeverStopsTheOthers() {
        Payment first = payment("p1", "PM-1", PaymentStatus.PENDING);
        Payment second = payment("p2", "PM-2", PaymentStatus.PENDING);
        when(repository.findPendingForRecovery(any(Instant.class), anyInt())).thenReturn(List.of(first, second));
        when(repository.findPaidForOrderHealing(any(Instant.class), anyInt())).thenReturn(List.of());
        doThrow(new IllegalStateException("falha")).when(reconciliationService).reconcile(first);

        PaymentRecoveryService.Report report = service.recover(Duration.ofHours(72), Duration.ofHours(2), 50);

        verify(reconciliationService).reconcile(second);
        assertThat(report.pendingChecked()).isEqualTo(2);
        assertThat(report.pendingFailed()).isEqualTo(1);
    }

    @Test
    void aPaidChargeWhoseOrderIsStillPendingHealsTheOrderAndAnAlreadyConfirmedOneIsANoOp() {
        Payment paidA = payment("p1", "PM-1", PaymentStatus.PAID);
        Payment paidB = payment("p2", "PM-2", PaymentStatus.PAID);
        when(repository.findPendingForRecovery(any(Instant.class), anyInt())).thenReturn(List.of());
        when(repository.findPaidForOrderHealing(any(Instant.class), anyInt())).thenReturn(List.of(paidA, paidB));
        when(confirmOrderPaymentUseCase.execute("PM-1")).thenReturn(true);
        when(confirmOrderPaymentUseCase.execute("PM-2")).thenReturn(false);

        PaymentRecoveryService.Report report = service.recover(Duration.ofHours(72), Duration.ofHours(2), 50);

        verify(confirmOrderPaymentUseCase).execute("PM-1");
        verify(confirmOrderPaymentUseCase).execute("PM-2");
        assertThat(report.paidChecked()).isEqualTo(2);
        verify(reconciliationService, never()).reconcile(any(Payment.class));
    }

    @Test
    void aFailureConfirmingOneOrderNeverStopsTheOthers() {
        Payment paidA = payment("p1", "PM-1", PaymentStatus.PAID);
        Payment paidB = payment("p2", "PM-2", PaymentStatus.PAID);
        when(repository.findPendingForRecovery(any(Instant.class), anyInt())).thenReturn(List.of());
        when(repository.findPaidForOrderHealing(any(Instant.class), anyInt())).thenReturn(List.of(paidA, paidB));
        when(confirmOrderPaymentUseCase.execute("PM-1")).thenThrow(new IllegalStateException("falha"));
        when(confirmOrderPaymentUseCase.execute("PM-2")).thenReturn(true);

        PaymentRecoveryService.Report report = service.recover(Duration.ofHours(72), Duration.ofHours(2), 50);

        assertThat(report.paidFailed()).isEqualTo(1);
        verify(confirmOrderPaymentUseCase).execute("PM-2");
    }

    @Test
    void theSchedulerNeverPropagatesAFailureAndValidatesItsConfiguration() {
        PaymentRecoveryService failing = org.mockito.Mockito.mock(PaymentRecoveryService.class);
        when(failing.recover(any(Duration.class), any(Duration.class), anyInt())).thenThrow(new IllegalStateException("banco fora"));
        PaymentRecoveryScheduler scheduler = new PaymentRecoveryScheduler(failing, Duration.ofHours(72), Duration.ofHours(2), 50);

        scheduler.run();

        verify(failing).recover(Duration.ofHours(72), Duration.ofHours(2), 50);
        assertThatThrownBy(() -> new PaymentRecoveryScheduler(failing, Duration.ZERO, Duration.ofHours(2), 50))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PaymentRecoveryScheduler(failing, Duration.ofHours(72), Duration.ofHours(2), 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PaymentRecoveryScheduler(failing, Duration.ofHours(72), Duration.ofHours(2), 201))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
