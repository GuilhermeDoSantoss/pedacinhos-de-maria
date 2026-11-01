package com.pedacinhodemaria.modules.payment.service;

import com.pedacinhodemaria.modules.payment.domain.InterventionReason;
import com.pedacinhodemaria.modules.payment.domain.OrphanCharge;
import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.domain.PaymentEventType;
import com.pedacinhodemaria.modules.payment.domain.PaymentStatus;
import com.pedacinhodemaria.modules.payment.domain.ProviderCharge;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGateway;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayStatus;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayUnavailableException;
import com.pedacinhodemaria.modules.payment.support.FailingWritesRepository;
import com.pedacinhodemaria.modules.payment.support.InMemoryPaymentReservationRepository;
import com.pedacinhodemaria.modules.payment.support.MutableClock;
import com.pedacinhodemaria.shared.exception.PaymentEvidencePersistenceException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrphanChargeNeutralizerTest {

    private static final Instant T0 = Instant.parse("2026-10-31T12:00:00Z");

    @Mock private PaymentGateway gateway;

    private InMemoryPaymentReservationRepository repo;
    private FailingWritesRepository failing;
    private OrphanChargeNeutralizer neutralizer;

    @BeforeEach
    void setUp() {
        repo = new InMemoryPaymentReservationRepository();
        failing = new FailingWritesRepository(repo);
        neutralizer = new OrphanChargeNeutralizer(gateway, failing, new MutableClock(T0));
        repo.reserve(Payment.reserve("p1", "PM-ONL01", new BigDecimal("30.90"), "SANDBOX", T0));
    }

    private void concludeWith(String chargeId) {
        repo.completeByEvidence("p1", new ProviderCharge(chargeId, "qr", "copy"), T0);
    }

    private PaymentGatewayStatus status(String chargeId, PaymentEventType state) {
        return new PaymentGatewayStatus(chargeId, "p1", new BigDecimal("30.90"), "BRL", state);
    }

    private OrphanCharge onlyOrphan() {
        return repo.all().get(0).getOrphanCharges().get(0);
    }

    @Test
    void nothingIsDecidedWhileTheMainChargeIsStillUnknown() {
        neutralizer.registerAndNeutralize("p1", "Y");

        verifyNoInteractions(gateway);
        Payment stored = repo.all().get(0);
        assertThat(stored.getOrphanCharges()).hasSize(1);
        assertThat(stored.getStatus()).isEqualTo(PaymentStatus.CREATED);
    }

    @Test
    void theExtraChargeIsPersistedBeforeAnyCancellationIsAttempted() {
        concludeWith("X");
        when(gateway.cancelPayment("Y")).thenAnswer(inv -> {
            assertThat(repo.all().get(0).getOrphanCharges()).extracting("providerTransactionId").containsExactly("Y");
            return status("Y", PaymentEventType.PAYMENT_CANCELLED);
        });

        neutralizer.registerAndNeutralize("p1", "Y");

        assertThat(onlyOrphan().isSettled()).isTrue();
    }

    @Test
    void theMainChargeIsNeverCancelledAndAnAlreadySettledExtraChargeIsNotCancelledAgain() {
        concludeWith("X");
        when(gateway.cancelPayment("Y")).thenReturn(status("Y", PaymentEventType.PAYMENT_EXPIRED));

        neutralizer.registerAndNeutralize("p1", "Y");
        neutralizer.resolvePending(repo.all().get(0));
        neutralizer.registerAndNeutralize("p1", "X");

        verify(gateway, times(1)).cancelPayment("Y");
        verify(gateway, never()).cancelPayment("X");
        assertThat(repo.all().get(0).getInterventionReason()).isNull();
    }

    @Test
    void anUnconfirmedCancellationIsRetriedByReconciliationAndKeepsTheIntervention() {
        concludeWith("X");
        when(gateway.cancelPayment("Y"))
                .thenThrow(new PaymentGatewayUnavailableException("timeout"))
                .thenReturn(status("Y", PaymentEventType.PAYMENT_CANCELLED));

        neutralizer.registerAndNeutralize("p1", "Y");
        assertThat(repo.all().get(0).getInterventionReason()).isEqualTo(InterventionReason.ORPHAN_CHARGE_CANCEL_UNCONFIRMED);

        neutralizer.resolvePending(repo.all().get(0));

        Payment stored = repo.all().get(0);
        assertThat(onlyOrphan().isSettled()).isTrue();
        assertThat(stored.getInterventionReason()).isEqualTo(InterventionReason.ORPHAN_CHARGE_CANCEL_UNCONFIRMED);
        assertThat(stored.blocksNewAttempt()).isTrue();
    }

    // ---------- falha real de gravação ----------

    @Test
    void aTransientWriteFailureIsRetriedAndTheExtraChargeIsStillRecordedBeforeCancelling() {
        concludeWith("X");
        failing.failNextMutations(2);
        when(gateway.cancelPayment("Y")).thenReturn(status("Y", PaymentEventType.PAYMENT_CANCELLED));

        neutralizer.registerAndNeutralize("p1", "Y");

        assertThat(onlyOrphan().getProviderTransactionId()).isEqualTo("Y");
        assertThat(onlyOrphan().isSettled()).isTrue();
        assertThat(failing.mutateCalls()).isGreaterThanOrEqualTo(4);
    }

    @Test
    void whenTheExtraChargeCannotBeRecordedTheFailureIsNeverSwallowedAndCancellationIsStillAttempted() {
        concludeWith("X");
        failing.failAllMutations();
        when(gateway.cancelPayment("Y")).thenReturn(status("Y", PaymentEventType.PAYMENT_CANCELLED));

        assertThatThrownBy(() -> neutralizer.registerAndNeutralize("p1", "Y"))
                .isInstanceOf(PaymentEvidencePersistenceException.class);

        assertThat(failing.mutateCalls()).isEqualTo(OrphanChargeNeutralizer.PERSIST_ATTEMPTS);
        verify(gateway, times(1)).cancelPayment("Y");
        assertThat(repo.all().get(0).getOrphanCharges()).isEmpty();
    }

    @Test
    void aFailingCancellationDoesNotHideThePersistenceFailure() {
        concludeWith("X");
        failing.failAllMutations();
        when(gateway.cancelPayment("Y")).thenThrow(new PaymentGatewayUnavailableException("timeout"));

        assertThatThrownBy(() -> neutralizer.registerAndNeutralize("p1", "Y"))
                .isInstanceOf(PaymentEvidencePersistenceException.class);
    }

    @Test
    void aFailureWhileRecordingTheOutcomeKeepsTheExtraChargeOpenAndRecoverableByTheNextReconciliation() {
        concludeWith("X");
        failing.failAfter(1); // o registro passa; o resultado da consulta não consegue ser gravado
        when(gateway.cancelPayment("Y")).thenReturn(status("Y", PaymentEventType.PAYMENT_CANCELLED));

        neutralizer.registerAndNeutralize("p1", "Y");

        assertThat(onlyOrphan().isSettled()).isFalse();
        assertThat(repo.all().get(0).blocksNewAttempt()).isTrue();

        FailingWritesRepository healthy = new FailingWritesRepository(repo);
        new OrphanChargeNeutralizer(gateway, healthy, new MutableClock(T0)).resolvePending(repo.all().get(0));

        assertThat(onlyOrphan().isSettled()).isTrue();
        assertThat(repo.all().get(0).blocksNewAttempt()).isFalse();
    }

    // ---------- verificação estrita dos identificadores ----------

    private void assertNeverTreatedAsEnded(PaymentGatewayStatus providerAnswer) {
        concludeWith("X");
        when(gateway.cancelPayment("Y")).thenReturn(providerAnswer);

        neutralizer.registerAndNeutralize("p1", "Y");

        assertThat(onlyOrphan().isSettled()).isFalse();
        assertThat(onlyOrphan().getLastKnownState()).isNull();
        assertThat(repo.all().get(0).getInterventionReason()).isEqualTo(InterventionReason.ORPHAN_CHARGE_MISMATCH);
        assertThat(repo.all().get(0).blocksNewAttempt()).isTrue();
    }

    @Test
    void aMissingProviderChargeIdIsNeverTreatedAsEnded() {
        assertNeverTreatedAsEnded(new PaymentGatewayStatus(null, "p1", new BigDecimal("30.90"), "BRL", PaymentEventType.PAYMENT_CANCELLED));
    }

    @Test
    void aDifferentProviderChargeIdIsNeverTreatedAsEnded() {
        assertNeverTreatedAsEnded(new PaymentGatewayStatus("OUTRA", "p1", new BigDecimal("30.90"), "BRL", PaymentEventType.PAYMENT_CANCELLED));
    }

    @Test
    void aMissingOrDifferentReferenceIsNeverTreatedAsEnded() {
        assertNeverTreatedAsEnded(new PaymentGatewayStatus("Y", null, new BigDecimal("30.90"), "BRL", PaymentEventType.PAYMENT_CANCELLED));
    }

    @Test
    void aMissingOrDifferentAmountIsNeverTreatedAsEnded() {
        assertNeverTreatedAsEnded(new PaymentGatewayStatus("Y", "p1", null, "BRL", PaymentEventType.PAYMENT_CANCELLED));
    }

    @Test
    void aMissingOrDifferentCurrencyIsNeverTreatedAsEnded() {
        assertNeverTreatedAsEnded(new PaymentGatewayStatus("Y", "p1", new BigDecimal("30.90"), null, PaymentEventType.PAYMENT_CANCELLED));
    }

    @Test
    void aMissingStateIsNeverTreatedAsEnded() {
        assertNeverTreatedAsEnded(new PaymentGatewayStatus("Y", "p1", new BigDecimal("30.90"), "BRL", null));
    }

    @Test
    void aFullyMatchingFinalStateIsTheOnlyThingThatEndsTheExtraCharge() {
        concludeWith("X");
        when(gateway.cancelPayment("Y")).thenReturn(status("Y", PaymentEventType.PAYMENT_EXPIRED));

        neutralizer.registerAndNeutralize("p1", "Y");

        assertThat(onlyOrphan().isSettled()).isTrue();
        verify(gateway, never()).cancelPayment("X");
    }
}
