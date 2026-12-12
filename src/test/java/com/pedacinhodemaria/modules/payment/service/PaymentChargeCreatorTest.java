package com.pedacinhodemaria.modules.payment.service;

import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.domain.PaymentMode;
import com.pedacinhodemaria.modules.payment.domain.InterventionReason;
import com.pedacinhodemaria.modules.order.repository.OrderRepository;
import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.domain.PaymentEvent;
import com.pedacinhodemaria.modules.payment.domain.PaymentEventType;
import com.pedacinhodemaria.modules.payment.domain.PaymentStatus;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGateway;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayInvalidResponseException;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayRequest;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayResponse;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayStatus;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayUnavailableException;
import com.pedacinhodemaria.modules.payment.mapper.PaymentMapper;
import com.pedacinhodemaria.modules.payment.repository.PaymentRepository;
import com.pedacinhodemaria.modules.payment.repository.PaymentReservationRepository;
import com.pedacinhodemaria.modules.payment.support.FailingWritesRepository;
import com.pedacinhodemaria.modules.payment.support.InMemoryPaymentReservationRepository;
import com.pedacinhodemaria.modules.payment.support.MutableClock;
import com.pedacinhodemaria.shared.exception.PaymentEvidencePersistenceException;
import com.pedacinhodemaria.shared.exception.PaymentNotAllowedException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.stubbing.Answer;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Reserva antes do provedor, posse atômica, resultado desconhecido em quarentena, execução superada e
 * cobrança extra. Usa o repositório em memória, com a mesma semântica atômica do MongoDB.
 */
@ExtendWith(MockitoExtension.class)
class PaymentChargeCreatorTest {

    private static final Instant T0 = Instant.parse("2026-10-31T12:00:00Z");

    @Mock private PaymentGateway gateway;

    private MutableClock clock;
    private InMemoryPaymentReservationRepository repo;
    private Order order;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(T0);
        repo = new InMemoryPaymentReservationRepository();
        order = Order.builder().orderCode("PM-P4001").paymentMode(PaymentMode.ONLINE)
                .status(OrderStatus.PENDING_PAYMENT).totalPrice(new BigDecimal("30.90")).build();
        lenient().when(gateway.providerName()).thenReturn("SANDBOX");
    }

    private PaymentChargeCreator creator(Duration replayWindow) {
        return creator(replayWindow, repo);
    }

    private PaymentChargeCreator creator(Duration replayWindow, PaymentReservationRepository repository) {
        PaymentCreationPolicy policy = new PaymentCreationPolicy(Duration.ofSeconds(45), replayWindow);
        OrphanChargeNeutralizer neutralizer = new OrphanChargeNeutralizer(gateway, repository, clock);
        return new PaymentChargeCreator(repository, gateway, neutralizer, policy, clock, () -> true);
    }

    private PaymentGatewayResponse response(String chargeId) {
        return new PaymentGatewayResponse(chargeId, "qr-" + chargeId, "copy-" + chargeId, clock.instant().plus(Duration.ofMinutes(30)));
    }

    private PaymentGatewayStatus statusOf(String chargeId, PaymentEventType state) {
        return new PaymentGatewayStatus(chargeId, repo.all().get(0).getPaymentId(), new BigDecimal("30.90"), "BRL", state);
    }

    @Test
    void theReservationIsPersistedBeforeTheProviderIsCalledWithTheStableKeyAndFrozenAmount() {
        PaymentChargeCreator creator = creator(Duration.ZERO);
        when(gateway.createPayment(any(PaymentGatewayRequest.class))).thenAnswer(inv -> {
            PaymentGatewayRequest request = inv.getArgument(0);
            Payment reserved = repo.findByPaymentId(request.paymentId()).orElseThrow();
            assertThat(reserved.getStatus()).isEqualTo(PaymentStatus.CREATED);
            assertThat(reserved.getAmount()).isEqualByComparingTo("30.90");
            assertThat(reserved.getCreationClaimToken()).isNotBlank();
            assertThat(request.amount()).isEqualByComparingTo("30.90");
            return response("ORD-1");
        });

        Payment payment = creator.createNew(order);

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(payment.getProviderTransactionId()).isEqualTo("ORD-1");
        assertThat(payment.getCreationClaimToken()).isNull();
        assertThat(payment.getPaymentMethod().name()).isEqualTo("PIX");
    }

    @Test
    void theCustomerWindowCountsFromReadyAtNotFromTheReservation() {
        PaymentChargeCreator creator = creator(Duration.ZERO);
        when(gateway.createPayment(any(PaymentGatewayRequest.class))).thenAnswer(inv -> {
            clock.advance(Duration.ofSeconds(3));
            return response("ORD-1");
        });

        Payment payment = creator.createNew(order);

        assertThat(payment.getCreatedAt()).isEqualTo(T0);
        assertThat(payment.getReadyAt()).isEqualTo(T0.plusSeconds(3));
        assertThat(payment.getExpiresAt()).isEqualTo(payment.getReadyAt().plus(Duration.ofMinutes(5)));
    }

    @Test
    void aProviderExpiryEarlierThanFiveMinutesIsKept() {
        PaymentChargeCreator creator = creator(Duration.ZERO);
        Instant providerExpiry = T0.plus(Duration.ofMinutes(2));
        when(gateway.createPayment(any(PaymentGatewayRequest.class)))
                .thenReturn(new PaymentGatewayResponse("ORD-1", "qr", "copy", providerExpiry));

        assertThat(creator.createNew(order).getExpiresAt()).isEqualTo(providerExpiry);
    }

    @Test
    void anUnknownResultKeepsTheReservationAndNeverOpensAnotherAttempt() {
        PaymentChargeCreator creator = creator(Duration.ZERO);
        when(gateway.createPayment(any(PaymentGatewayRequest.class)))
                .thenThrow(new PaymentGatewayUnavailableException("timeout"));

        assertThatThrownBy(() -> creator.createNew(order)).isInstanceOf(PaymentGatewayUnavailableException.class);

        List<Payment> stored = repo.all();
        assertThat(stored).hasSize(1);
        assertThat(stored.get(0).getStatus()).isEqualTo(PaymentStatus.CREATED);
        assertThat(stored.get(0).getProviderTransactionId()).isNull();
        assertThat(stored.get(0).getCreationAttempts()).isEqualTo(1);
        assertThat(stored.get(0).getCreationClaimToken()).isNull();

        assertThatThrownBy(() -> creator.createNew(order)).isInstanceOf(PaymentNotAllowedException.class);
        assertThat(repo.all()).hasSize(1);
        verify(gateway, times(1)).createPayment(any(PaymentGatewayRequest.class));
    }

    @Test
    void thePassageOfTimeNeverReleasesAnAmbiguousReservationNorTriggersAReplayByDefault() {
        PaymentChargeCreator creator = creator(Duration.ZERO);
        when(gateway.createPayment(any(PaymentGatewayRequest.class)))
                .thenThrow(new PaymentGatewayUnavailableException("timeout"));
        assertThatThrownBy(() -> creator.createNew(order)).isInstanceOf(PaymentGatewayUnavailableException.class);

        clock.advance(Duration.ofDays(10));

        assertThatThrownBy(() -> creator.createNew(order))
                .isInstanceOfSatisfying(PaymentNotAllowedException.class, ex -> assertThat(ex.getMessage()).contains("confirmando"));
        assertThat(repo.all()).hasSize(1);
        verify(gateway, times(1)).createPayment(any(PaymentGatewayRequest.class));
    }

    @Test
    void anInvalidResponseWithoutAChargeIdIsAmbiguousAndNeverConcludesTheReservation() {
        PaymentChargeCreator creator = creator(Duration.ZERO);
        when(gateway.createPayment(any(PaymentGatewayRequest.class)))
                .thenReturn(new PaymentGatewayResponse(" ", "qr", "copy", T0.plusSeconds(600)));

        assertThatThrownBy(() -> creator.createNew(order)).isInstanceOf(PaymentGatewayInvalidResponseException.class);

        assertThat(repo.all().get(0).getStatus()).isEqualTo(PaymentStatus.CREATED);
        assertThat(repo.all().get(0).getProviderTransactionId()).isNull();
    }

    @Test
    void withReplayEnabledTheSameKeyAndTheOriginalAmountAreReusedInsideTheWindow() {
        PaymentChargeCreator creator = creator(Duration.ofSeconds(60));
        when(gateway.createPayment(any(PaymentGatewayRequest.class)))
                .thenThrow(new PaymentGatewayUnavailableException("timeout"))
                .thenReturn(response("ORD-1"));
        assertThatThrownBy(() -> creator.createNew(order)).isInstanceOf(PaymentGatewayUnavailableException.class);
        clock.advance(Duration.ofSeconds(10));
        Order repriced = Order.builder().orderCode("PM-P4001").paymentMode(PaymentMode.ONLINE)
                .status(OrderStatus.PENDING_PAYMENT).totalPrice(new BigDecimal("99.99")).build();

        Payment payment = creator.createNew(repriced);

        ArgumentCaptor<PaymentGatewayRequest> requests = ArgumentCaptor.forClass(PaymentGatewayRequest.class);
        verify(gateway, times(2)).createPayment(requests.capture());
        assertThat(requests.getAllValues().get(1).paymentId()).isEqualTo(requests.getAllValues().get(0).paymentId());
        assertThat(requests.getAllValues().get(1).amount()).isEqualByComparingTo("30.90");
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(repo.all()).hasSize(1);
    }

    @Test
    void withReplayEnabledNothingIsRepeatedOutsideTheWindow() {
        PaymentChargeCreator creator = creator(Duration.ofSeconds(60));
        when(gateway.createPayment(any(PaymentGatewayRequest.class)))
                .thenThrow(new PaymentGatewayUnavailableException("timeout"));
        assertThatThrownBy(() -> creator.createNew(order)).isInstanceOf(PaymentGatewayUnavailableException.class);

        clock.advance(Duration.ofSeconds(61));

        assertThatThrownBy(() -> creator.createNew(order)).isInstanceOf(PaymentNotAllowedException.class);
        verify(gateway, times(1)).createPayment(any(PaymentGatewayRequest.class));
        assertThat(repo.all()).hasSize(1);
    }

    @Test
    void aLiveLeaseBlocksAnotherExecutionFromCallingTheProvider() {
        PaymentChargeCreator creator = creator(Duration.ofSeconds(60));
        AtomicInteger calls = new AtomicInteger();
        when(gateway.createPayment(any(PaymentGatewayRequest.class))).thenAnswer(inv -> {
            calls.incrementAndGet();
            assertThatThrownBy(() -> creator.resume(repo.all().get(0))).isInstanceOf(PaymentNotAllowedException.class);
            return response("ORD-1");
        });

        creator.createNew(order);

        assertThat(calls.get()).isEqualTo(1);
    }

    private Payment runSupersededScenario(String ownCharge, Answer<?> cancelAnswer) {
        stubSuperseded(ownCharge, cancelAnswer, repo).createNew(order);
        return repo.all().get(0);
    }

    /** A primeira execução perde a posse no meio da chamada; a segunda conclui com X; a primeira recebe ownCharge. */
    private PaymentChargeCreator stubSuperseded(String ownCharge, Answer<?> cancelAnswer, PaymentReservationRepository repository) {
        PaymentChargeCreator creator = creator(Duration.ofSeconds(120), repository);
        AtomicInteger calls = new AtomicInteger();
        when(gateway.createPayment(any(PaymentGatewayRequest.class))).thenAnswer(inv -> {
            if (calls.incrementAndGet() == 1) {
                clock.advance(Duration.ofSeconds(50)); // a posse da primeira execução venceu
                Payment concluded = creator.resume(repo.all().get(0));
                assertThat(concluded.getProviderTransactionId()).isEqualTo("X");
                return response(ownCharge);
            }
            return response("X");
        });
        lenient().when(gateway.cancelPayment(anyString())).thenAnswer(cancelAnswer);
        return creator;
    }

    @Test
    void aSupersededExecutionNeverOverwritesTheValidConclusionAndItsExtraChargeIsCancelled() {
        Payment stored = runSupersededScenario("Y", inv -> statusOf(inv.getArgument(0), PaymentEventType.PAYMENT_CANCELLED));

        assertThat(stored.getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(stored.getProviderTransactionId()).isEqualTo("X");
        assertThat(stored.getQrCode()).isEqualTo("qr-X");
        assertThat(stored.getOrphanCharges()).hasSize(1);
        assertThat(stored.getOrphanCharges().get(0).getProviderTransactionId()).isEqualTo("Y");
        assertThat(stored.getOrphanCharges().get(0).isSettled()).isTrue();
        assertThat(stored.getInterventionReason()).isNull();
        assertThat(stored.hasUnresolvedOrphans()).isFalse();
        // duas execuções chamaram o provedor: a tentativa só libera uma nova cobrança depois de revisão humana
        assertThat(stored.getCreationAttempts()).isEqualTo(2);
        assertThat(stored.needsHumanReview()).isTrue();
        verify(gateway, never()).cancelPayment("X");
        verify(gateway, times(2)).createPayment(any(PaymentGatewayRequest.class));
    }

    @Test
    void aSupersededExecutionThatReceivedTheSameChargeLeavesNoExtraCharge() {
        Payment stored = runSupersededScenario("X", inv -> {
            throw new AssertionError("nenhum cancelamento era esperado");
        });

        assertThat(stored.getProviderTransactionId()).isEqualTo("X");
        assertThat(stored.getOrphanCharges()).isEmpty();
        verify(gateway, never()).cancelPayment(anyString());
    }

    @Test
    void anExtraChargeWhoseCancellationFailsIsPreservedAndFlaggedForIntervention() {
        Payment stored = runSupersededScenario("Y", inv -> {
            throw new PaymentGatewayUnavailableException("timeout");
        });

        assertThat(stored.getProviderTransactionId()).isEqualTo("X");
        assertThat(stored.getOrphanCharges().get(0).isSettled()).isFalse();
        assertThat(stored.getInterventionReason()).isEqualTo(InterventionReason.ORPHAN_CHARGE_CANCEL_UNCONFIRMED);
        assertThat(stored.blocksNewAttempt()).isTrue();
    }

    @Test
    void anExtraChargeThatTheProviderKeepsPayableAfterCancelIsNotConsideredNeutralised() {
        Payment stored = runSupersededScenario("Y", inv -> statusOf(inv.getArgument(0), PaymentEventType.PROVIDER_ACCEPTED));

        assertThat(stored.getOrphanCharges().get(0).isSettled()).isFalse();
        assertThat(stored.getInterventionReason()).isEqualTo(InterventionReason.ORPHAN_CHARGE_CANCEL_UNCONFIRMED);
        assertThat(stored.blocksNewAttempt()).isTrue();
    }

    @Test
    void anApprovedExtraChargeIsADuplicatePaymentAndRequiresIntervention() {
        Payment stored = runSupersededScenario("Y", inv -> statusOf(inv.getArgument(0), PaymentEventType.PAYMENT_APPROVED));

        assertThat(stored.getOrphanCharges().get(0).getLastKnownState()).isEqualTo(PaymentEventType.PAYMENT_APPROVED);
        assertThat(stored.getOrphanCharges().get(0).isSettled()).isFalse();
        assertThat(stored.getInterventionReason()).isEqualTo(InterventionReason.ORPHAN_CHARGE_APPROVED);
        assertThat(stored.getProviderTransactionId()).isEqualTo("X");
    }

    @Test
    void anExtraChargeWithAnotherReferenceOrAmountIsFlaggedAsMismatch() {
        Payment stored = runSupersededScenario("Y", inv ->
                new PaymentGatewayStatus(inv.getArgument(0), "outra-referencia", new BigDecimal("30.90"), "BRL",
                        PaymentEventType.PAYMENT_CANCELLED));

        assertThat(stored.getInterventionReason()).isEqualTo(InterventionReason.ORPHAN_CHARGE_MISMATCH);
        assertThat(stored.getOrphanCharges().get(0).isSettled()).isFalse();
        assertThat(stored.blocksNewAttempt()).isTrue();
    }

    @Test
    void aReservationClosedWhileAnExecutionWasInFlightTurnsItsChargeIntoAnExtraChargeThatIsNeverLost() {
        PaymentChargeCreator creator = creator(Duration.ofSeconds(120));
        ResolveAmbiguousReservationUseCase resolver = new ResolveAmbiguousReservationUseCase(repo, gateway, clock);
        when(gateway.createPayment(any(PaymentGatewayRequest.class))).thenAnswer(inv -> {
            clock.advance(Duration.ofSeconds(50));
            resolver.confirmNoChargeExists(repo.all().get(0).getPaymentId(), "protocolo-123");
            return response("Y");
        });
        when(gateway.cancelPayment("Y")).thenAnswer(inv -> statusOf("Y", PaymentEventType.PAYMENT_CANCELLED));

        assertThatThrownBy(() -> creator.createNew(order)).isInstanceOf(PaymentNotAllowedException.class);

        Payment stored = repo.all().get(0);
        assertThat(stored.getStatus()).isEqualTo(PaymentStatus.CANCELLED);
        assertThat(stored.getProviderTransactionId()).isNull();
        assertThat(stored.getOrphanCharges()).hasSize(1);
        assertThat(stored.getOrphanCharges().get(0).isSettled()).isTrue();
        // a reserva foi encerrada com uma posse ainda registrada: fica marcada e bloqueada até revisão humana
        assertThat(stored.isExecutionUnaccounted()).isTrue();
        assertThat(stored.blocksNewAttempt()).isTrue();
        verify(gateway).cancelPayment("Y");
    }

    @Test
    void whenTheExtraChargeCannotBeRecordedTheRequestFailsAndTheStoredStateStillBlocksANewChargeAfterARestart() {
        FailingWritesRepository failing = new FailingWritesRepository(repo);
        failing.failAllMutations();
        PaymentChargeCreator creator = stubSuperseded("Y", inv -> statusOf("Y", PaymentEventType.PAYMENT_CANCELLED), failing);

        assertThatThrownBy(() -> creator.createNew(order)).isInstanceOf(PaymentEvidencePersistenceException.class);

        // o que está gravado: a cobrança X válida, nenhum registro de Y, e duas execuções contabilizadas
        Payment stored = repo.all().get(0);
        assertThat(stored.getProviderTransactionId()).isEqualTo("X");
        assertThat(stored.getOrphanCharges()).isEmpty();
        assertThat(stored.getCreationAttempts()).isEqualTo(2);
        verify(gateway).cancelPayment("Y");

        // "reinicialização": estado lido do armazenamento, X termina e um novo pedido de cobrança chega
        stored.apply(PaymentEvent.builder().providerEventId("X:PAYMENT_EXPIRED").type(PaymentEventType.PAYMENT_EXPIRED)
                .occurredAt(T0).receivedAt(T0).build());
        assertThat(stored.isActive()).isFalse();
        assertThat(stored.blocksNewAttempt()).isTrue();

        OrderRepository orders = mock(OrderRepository.class);
        PaymentRepository payments = mock(PaymentRepository.class);
        PaymentChargeCreator creatorMock = mock(PaymentChargeCreator.class);
        when(orders.findByOrderCode("PM-P4001")).thenReturn(Optional.of(order));
        when(payments.findByOrderCodeOrderByCreatedAtDesc("PM-P4001")).thenReturn(List.of(stored));
        CreatePaymentUseCase restarted = new CreatePaymentUseCase(orders, payments, mock(PaymentMapper.class),
                mock(PaymentReconciliationService.class), creatorMock);

        assertThatThrownBy(() -> restarted.execute("PM-P4001")).isInstanceOf(PaymentNotAllowedException.class);
        verify(creatorMock, never()).createNew(any(Order.class));
    }

    @Test
    void aTransientWriteFailureWhileRegisteringTheExtraChargeIsRetriedAndTheFlowCompletes() {
        FailingWritesRepository failing = new FailingWritesRepository(repo);
        failing.failNextMutations(2);
        PaymentChargeCreator creator = stubSuperseded("Y", inv -> statusOf("Y", PaymentEventType.PAYMENT_CANCELLED), failing);

        Payment returned = creator.createNew(order);

        assertThat(returned.getProviderTransactionId()).isEqualTo("X");
        assertThat(repo.all().get(0).getOrphanCharges()).hasSize(1);
        assertThat(repo.all().get(0).getOrphanCharges().get(0).isSettled()).isTrue();
    }

    @Test
    void aChargeTheProviderReturnedAlreadyExpiredIsTrackedButNeverHandedToTheCustomer() {
        PaymentChargeCreator creator = creator(Duration.ZERO);
        when(gateway.createPayment(any(PaymentGatewayRequest.class)))
                .thenAnswer(inv -> new PaymentGatewayResponse("ORD-1", "qr", "copy", clock.instant().minusSeconds(60)));

        assertThatThrownBy(() -> creator.createNew(order)).isInstanceOf(PaymentGatewayInvalidResponseException.class);

        Payment stored = repo.all().get(0);
        assertThat(stored.getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(stored.getProviderTransactionId()).isEqualTo("ORD-1");
        assertThat(stored.isPastDeadline(clock.instant())).isTrue();
    }

    @Test
    void underRealConcurrencyExactlyOneExecutionCallsTheProviderAndExactlyOneAttemptExists() throws Exception {
        PaymentChargeCreator creator = creator(Duration.ZERO);
        AtomicInteger providerCalls = new AtomicInteger();
        when(gateway.createPayment(any(PaymentGatewayRequest.class))).thenAnswer(inv -> {
            providerCalls.incrementAndGet();
            Thread.sleep(50);
            return response("ORD-1");
        });

        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Object>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                start.await();
                try {
                    return creator.createNew(order);
                } catch (PaymentNotAllowedException ex) {
                    return ex;
                }
            }));
        }
        start.countDown();
        int returned = 0;
        for (Future<Object> future : futures) {
            Object outcome = future.get(10, TimeUnit.SECONDS);
            if (outcome instanceof Payment payment) {
                assertThat(payment.getProviderTransactionId()).isEqualTo("ORD-1");
                returned++;
            }
        }
        pool.shutdownNow();

        assertThat(providerCalls.get()).isEqualTo(1);
        assertThat(returned).isGreaterThanOrEqualTo(1);
        assertThat(repo.all()).hasSize(1);
        assertThat(repo.all().get(0).getStatus()).isEqualTo(PaymentStatus.PENDING);
    }

    @Test
    void theCustomerWindowIsExactlyFiveMinutesFromTheMomentTheChargeIsReady() {
        PaymentChargeCreator creator = creator(Duration.ZERO);
        when(gateway.createPayment(any(PaymentGatewayRequest.class))).thenAnswer(inv -> {
            clock.advance(Duration.ofSeconds(2));
            return response("ORD-1");
        });

        Payment payment = creator.createNew(order);

        assertThat(Duration.between(payment.getReadyAt(), payment.getExpiresAt())).isEqualTo(Duration.ofMinutes(5));
    }

    @Test
    void aChargeWhoseProviderGaveNoExpiryStillGetsTheFiveMinuteWindow() {
        PaymentChargeCreator creator = creator(Duration.ZERO);
        when(gateway.createPayment(any(PaymentGatewayRequest.class)))
                .thenReturn(new PaymentGatewayResponse("ORD-1", "qr", "copy", null));

        Payment payment = creator.createNew(order);

        assertThat(payment.getExpiresAt()).isEqualTo(payment.getReadyAt().plus(Duration.ofMinutes(5)));
    }

    @Test
    void onlineOrderWaitingForPaymentGetsAPixChargeFromTheBackendAmountWithAFiveMinuteLimit() {
        PaymentChargeCreator creator = creator(Duration.ZERO);
        when(gateway.createPayment(any(PaymentGatewayRequest.class))).thenReturn(response("ORD-1"));

        Payment payment = creator.createNew(order);

        ArgumentCaptor<PaymentGatewayRequest> request = ArgumentCaptor.forClass(PaymentGatewayRequest.class);
        verify(gateway).createPayment(request.capture());
        assertThat(request.getValue().amount()).isEqualByComparingTo("30.90");
        assertThat(request.getValue().paymentId()).isEqualTo(payment.getPaymentId());
        assertThat(payment.getPaymentMethod().name()).isEqualTo("PIX");
        assertThat(payment.getProvider()).isEqualTo("SANDBOX");
        assertThat(payment.getOrderCode()).isEqualTo("PM-P4001");
        assertThat(Duration.between(payment.getReadyAt(), payment.getExpiresAt())).isEqualTo(Duration.ofMinutes(5));
    }

    @Test
    void aChargeThatExpiresExactlyWhenItIsReadyIsAlsoNeverHandedToTheCustomer() {
        PaymentChargeCreator creator = creator(Duration.ZERO);
        when(gateway.createPayment(any(PaymentGatewayRequest.class)))
                .thenAnswer(inv -> new PaymentGatewayResponse("ORD-1", "qr", "copy", clock.instant()));

        assertThatThrownBy(() -> creator.createNew(order)).isInstanceOf(PaymentGatewayInvalidResponseException.class);

        assertThat(repo.all().get(0).getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(repo.all().get(0).getProviderTransactionId()).isEqualTo("ORD-1");
    }

    @Test
    void recoversFromConcurrentCreationRaceByReturningTheWinningAttempt() {
        PaymentChargeCreator creator = creator(Duration.ZERO);
        Payment winner = Payment.reserve("winner-id", "PM-P4001", new BigDecimal("30.90"), "SANDBOX", T0);
        repo.reserve(winner);
        repo.completeByEvidence("winner-id", new com.pedacinhodemaria.modules.payment.domain.ProviderCharge("ORD-W", "qr", "copy"), T0);
        repo.mutate("winner-id", p -> { });

        Payment returned = creator.createNew(order);

        assertThat(returned.getPaymentId()).isEqualTo("winner-id");
        verify(gateway, never()).createPayment(any(PaymentGatewayRequest.class));
        assertThat(repo.all()).hasSize(1);
    }
}
