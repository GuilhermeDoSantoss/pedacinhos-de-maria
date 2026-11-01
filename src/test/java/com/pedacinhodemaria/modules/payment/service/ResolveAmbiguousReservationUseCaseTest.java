package com.pedacinhodemaria.modules.payment.service;

import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.domain.PaymentEventType;
import com.pedacinhodemaria.modules.payment.domain.PaymentStatus;
import com.pedacinhodemaria.modules.payment.domain.ProviderCharge;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGateway;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayStatus;
import com.pedacinhodemaria.modules.payment.repository.PaymentReservationRepository.ClaimRequest;
import com.pedacinhodemaria.modules.payment.support.InMemoryPaymentReservationRepository;
import com.pedacinhodemaria.modules.payment.support.MutableClock;
import com.pedacinhodemaria.shared.exception.PaymentNotAllowedException;
import com.pedacinhodemaria.shared.exception.PaymentVerificationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ResolveAmbiguousReservationUseCaseTest {

    private static final Instant T0 = Instant.parse("2026-10-31T12:00:00Z");

    @Mock private PaymentGateway gateway;

    private MutableClock clock;
    private InMemoryPaymentReservationRepository repo;
    private ResolveAmbiguousReservationUseCase useCase;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(T0);
        repo = new InMemoryPaymentReservationRepository();
        useCase = new ResolveAmbiguousReservationUseCase(repo, gateway, clock);
        repo.reserve(Payment.reserve("p1", "PM-ONL01", new BigDecimal("30.90"), "SANDBOX", T0));
    }

    private PaymentGatewayStatus remote(String chargeId, String reference, String amount, String currency) {
        return new PaymentGatewayStatus(chargeId, reference, new BigDecimal(amount), currency, PaymentEventType.PROVIDER_ACCEPTED);
    }

    @Test
    void adoptingAChargeTheProviderConfirmedLinksItButNeverHandsItToTheCustomer() {
        when(gateway.fetchPayment("ORD-9")).thenReturn(remote("ORD-9", "p1", "30.90", "BRL"));

        Payment adopted = useCase.adoptProviderCharge("p1", "ORD-9");

        assertThat(adopted.getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(adopted.getProviderTransactionId()).isEqualTo("ORD-9");
        assertThat(adopted.isPastDeadline(clock.instant())).isTrue();
        assertThat(adopted.getQrCode()).isNull();
    }

    @Test
    void aChargeWithAnotherReferenceAmountCurrencyOrIdIsNeverAdopted() {
        when(gateway.fetchPayment("A")).thenReturn(remote("A", "outro", "30.90", "BRL"));
        when(gateway.fetchPayment("B")).thenReturn(remote("B", "p1", "30.00", "BRL"));
        when(gateway.fetchPayment("C")).thenReturn(remote("C", "p1", "30.90", "USD"));
        when(gateway.fetchPayment("D")).thenReturn(remote("OUTRO-ID", "p1", "30.90", "BRL"));

        for (String id : new String[] {"A", "B", "C", "D"}) {
            assertThatThrownBy(() -> useCase.adoptProviderCharge("p1", id)).isInstanceOf(PaymentVerificationException.class);
        }

        assertThat(repo.all().get(0).getStatus()).isEqualTo(PaymentStatus.CREATED);
        assertThat(repo.all().get(0).getProviderTransactionId()).isNull();
    }

    private void assertNeverAdopted(PaymentGatewayStatus providerAnswer) {
        when(gateway.fetchPayment("ORD-9")).thenReturn(providerAnswer);

        assertThatThrownBy(() -> useCase.adoptProviderCharge("p1", "ORD-9")).isInstanceOf(PaymentVerificationException.class);

        assertThat(repo.all().get(0).getStatus()).isEqualTo(PaymentStatus.CREATED);
        assertThat(repo.all().get(0).getProviderTransactionId()).isNull();
    }

    @Test
    void aMissingCurrencyIsNotEnoughEvidenceToAdoptACharge() {
        assertNeverAdopted(new PaymentGatewayStatus("ORD-9", "p1", new BigDecimal("30.90"), null, PaymentEventType.PROVIDER_ACCEPTED));
    }

    @Test
    void aMissingChargeIdReferenceAmountOrStateIsNotEnoughEvidenceToAdoptACharge() {
        when(gateway.fetchPayment("ORD-9"))
                .thenReturn(new PaymentGatewayStatus(null, "p1", new BigDecimal("30.90"), "BRL", PaymentEventType.PROVIDER_ACCEPTED))
                .thenReturn(new PaymentGatewayStatus("ORD-9", null, new BigDecimal("30.90"), "BRL", PaymentEventType.PROVIDER_ACCEPTED))
                .thenReturn(new PaymentGatewayStatus("ORD-9", "p1", null, "BRL", PaymentEventType.PROVIDER_ACCEPTED))
                .thenReturn(new PaymentGatewayStatus("ORD-9", "p1", new BigDecimal("30.90"), "BRL", null));

        for (int i = 0; i < 4; i++) {
            assertThatThrownBy(() -> useCase.adoptProviderCharge("p1", "ORD-9")).isInstanceOf(PaymentVerificationException.class);
        }

        assertThat(repo.all().get(0).getStatus()).isEqualTo(PaymentStatus.CREATED);
    }

    @Test
    void adoptingWhileAClaimIsStillRegisteredMarksTheExecutionAsUnaccountedAndBlocksNewCharges() {
        repo.tryClaim("p1", new ClaimRequest("t", T0, T0.plus(Duration.ofSeconds(45)), null));
        when(gateway.fetchPayment("ORD-9")).thenReturn(remote("ORD-9", "p1", "30.90", "BRL"));

        Payment adopted = useCase.adoptProviderCharge("p1", "ORD-9");

        assertThat(adopted.isExecutionUnaccounted()).isTrue();
        assertThat(adopted.needsHumanReview()).isTrue();
    }

    @Test
    void adoptingAReleasedReservationDoesNotRequireReview() {
        when(gateway.fetchPayment("ORD-9")).thenReturn(remote("ORD-9", "p1", "30.90", "BRL"));

        assertThat(useCase.adoptProviderCharge("p1", "ORD-9").needsHumanReview()).isFalse();
    }

    @Test
    void closingAReservationWhoseClaimWasNeverReleasedLeavesItBlockedUntilReview() {
        repo.tryClaim("p1", new ClaimRequest("t", T0, T0.plus(Duration.ofSeconds(45)), null));
        clock.advance(Duration.ofSeconds(46));

        Payment closed = useCase.confirmNoChargeExists("p1", "protocolo-1");

        assertThat(closed.isExecutionUnaccounted()).isTrue();
        assertThat(closed.blocksNewAttempt()).isTrue();
        Payment reviewed = useCase.acknowledgeReview("p1", "revisao-1");
        assertThat(reviewed.blocksNewAttempt()).isFalse();
        assertThat(reviewed.getHumanReviewEvidence()).isEqualTo("revisao-1");
    }

    @Test
    void acknowledgingRequiresEvidenceAndNeverFreesAnExtraChargeThatIsStillOpen() {
        assertThatThrownBy(() -> useCase.acknowledgeReview("p1", " ")).isInstanceOf(PaymentNotAllowedException.class);

        repo.completeByEvidence("p1", new ProviderCharge("X", null, null), T0);
        repo.mutate("p1", payment -> {
            payment.addOrphanCandidate("Y", T0);
            payment.flagIntervention(com.pedacinhodemaria.modules.payment.domain.InterventionReason.ORPHAN_CHARGE_APPROVED, T0);
        });

        Payment reviewed = useCase.acknowledgeReview("p1", "revisao-2");

        assertThat(reviewed.getInterventionReason()).isNull();
        assertThat(reviewed.hasUnresolvedOrphans()).isTrue();
        assertThat(reviewed.blocksNewAttempt()).isTrue();
    }

    @Test
    void aBlankChargeIdIsRefusedWithoutAskingTheProvider() {
        assertThatThrownBy(() -> useCase.adoptProviderCharge("p1", " ")).isInstanceOf(PaymentVerificationException.class);
    }

    @Test
    void aReservationThatAlreadyHasAChargeCannotBeAdoptedAgain() {
        repo.completeByEvidence("p1", new ProviderCharge("ORD-1", null, null), T0);

        assertThatThrownBy(() -> useCase.adoptProviderCharge("p1", "ORD-2")).isInstanceOf(PaymentNotAllowedException.class);
    }

    @Test
    void closingRequiresEvidenceAndEndsTheReservationOnlyWhenNoOneIsCreatingIt() {
        assertThatThrownBy(() -> useCase.confirmNoChargeExists("p1", " ")).isInstanceOf(PaymentNotAllowedException.class);

        repo.tryClaim("p1", new ClaimRequest("t", T0, T0.plus(Duration.ofSeconds(45)), null));
        assertThatThrownBy(() -> useCase.confirmNoChargeExists("p1", "protocolo-1")).isInstanceOf(PaymentNotAllowedException.class);
        assertThat(repo.all().get(0).getStatus()).isEqualTo(PaymentStatus.CREATED);

        clock.advance(Duration.ofSeconds(46));
        Payment closed = useCase.confirmNoChargeExists("p1", "protocolo-1");

        assertThat(closed.getStatus()).isEqualTo(PaymentStatus.CANCELLED);
        assertThat(closed.isActive()).isFalse();
    }

    @Test
    void aReservationWithAChargeCannotBeClosedByHand() {
        repo.completeByEvidence("p1", new ProviderCharge("ORD-1", null, null), T0);

        assertThatThrownBy(() -> useCase.confirmNoChargeExists("p1", "protocolo-1")).isInstanceOf(PaymentNotAllowedException.class);
        assertThat(repo.all().get(0).getStatus()).isEqualTo(PaymentStatus.PENDING);
    }
}
