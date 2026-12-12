package com.pedacinhodemaria.modules.order.service;

import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.domain.OrderType;
import com.pedacinhodemaria.modules.order.domain.ReadyNotification;
import com.pedacinhodemaria.modules.order.domain.ReadyNotificationState;
import com.pedacinhodemaria.modules.order.domain.WhatsAppConsent;
import com.pedacinhodemaria.modules.order.domain.WhatsAppOptOutSource;
import com.pedacinhodemaria.modules.order.repository.OrderRepository;
import com.pedacinhodemaria.shared.exception.OrderNotFoundException;
import com.pedacinhodemaria.shared.exception.OrderNotReadyForNotificationException;
import com.pedacinhodemaria.shared.exception.PhoneNumberNotAvailableException;
import com.pedacinhodemaria.shared.exception.ReadyNotificationConfirmationRequiredException;
import com.pedacinhodemaria.shared.exception.ReadyNotificationConflictException;
import com.pedacinhodemaria.shared.exception.ReadyNotificationNotRecordedException;
import com.pedacinhodemaria.shared.exception.WhatsAppConsentRequiredException;
import com.pedacinhodemaria.shared.exception.WhatsAppConsentRevokedException;
import com.pedacinhodemaria.shared.exception.WhatsAppDisabledException;
import com.pedacinhodemaria.shared.exception.WhatsAppMessageRejectedException;
import com.pedacinhodemaria.shared.exception.WhatsAppResultUnknownException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Testa o use case de verdade, com dublês escritos à mão (sem Mockito) para o repositório, o
 * provedor e o registro. O registro em memória reproduz a regra de reserva atômica do banco, o que
 * permite exercitar concorrência real com várias threads.
 */
class SendOrderReadyWhatsAppMessageUseCaseTest {

    private static final String CODE = "PM-READY001";
    private static final String PHONE = "21999998888";

    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-06T12:00:00Z"));
    private final InMemoryStore store = new InMemoryStore();
    private final FakeSender sender = new FakeSender();
    private final FakeOptOutStore optOuts = new FakeOptOutStore();
    private static final WhatsAppConsent CONSENT = new WhatsAppConsent(
            Instant.parse("2026-11-06T11:00:00Z"), WhatsAppConsent.SOURCE_CUSTOMER_APP, WhatsAppConsent.TEXT_VERSION_V1);
    private final Map<String, Supplier<Order>> orders = new HashMap<>();
    private SendOrderReadyWhatsAppMessageUseCase useCase;

    @BeforeEach
    void setUp() {
        OrderRepository repository = (OrderRepository) Proxy.newProxyInstance(
                OrderRepository.class.getClassLoader(), new Class<?>[]{OrderRepository.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("findByOrderCode")) {
                        Supplier<Order> supplier = orders.get((String) args[0]);
                        return Optional.ofNullable(supplier == null ? null : supplier.get());
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
        useCase = new SendOrderReadyWhatsAppMessageUseCase(repository, store, optOuts, sender, new PhoneNumberNormalizer(), clock);
        givenOrder(OrderStatus.READY, PHONE);
    }

    private void givenOrder(OrderStatus status, String phone) {
        Order order = Order.builder().orderCode(CODE).status(status).phoneNumber(phone).customerName("Maria Silva Santos")
                .orderType(OrderType.TAKEAWAY).whatsappConsent(CONSENT).build();
        orders.put(CODE, () -> order);
    }

    private void givenOrderWithoutConsent(OrderStatus status, String phone) {
        Order order = Order.builder().orderCode(CODE).status(status).phoneNumber(phone).customerName("Maria Silva Santos")
                .orderType(OrderType.TAKEAWAY).build();
        orders.put(CODE, () -> order);
    }

    // ---------- envio desativado ----------

    @Test
    void whenWhatsAppIsDisabledNothingIsReadReservedOrSentAndNoRecordIsLeftBehind() {
        sender.enabled = false;

        assertThatThrownBy(() -> useCase.execute(CODE, false, "ana")).isInstanceOf(WhatsAppDisabledException.class);
        assertThatThrownBy(() -> useCase.execute(CODE, true, "ana")).isInstanceOf(WhatsAppDisabledException.class);

        assertThat(sender.calls()).isZero();
        assertThat(store.records).as("desativado não pode deixar registro UNKNOWN exigindo confirmação").isEmpty();
    }

    @Test
    void enablingItLaterWorksWithoutAnyLeftoverStateFromTheDisabledAttempts() {
        sender.enabled = false;
        assertThatThrownBy(() -> useCase.execute(CODE, false, "ana")).isInstanceOf(WhatsAppDisabledException.class);
        sender.enabled = true;

        useCase.execute(CODE, false, "ana");

        assertThat(store.records.get(CODE).getState()).isEqualTo(ReadyNotificationState.ACCEPTED);
        assertThat(store.records.get(CODE).getAttempts()).isEqualTo(1);
    }

    // ---------- consentimento e revogação ----------

    @Test
    void withoutTheCustomersConsentNothingIsReservedOrSentWhicheverScreenAsked() {
        givenOrderWithoutConsent(OrderStatus.READY, PHONE);

        assertThatThrownBy(() -> useCase.execute(CODE, false, "ana")).isInstanceOf(WhatsAppConsentRequiredException.class);
        assertThatThrownBy(() -> useCase.execute(CODE, true, "ana"))
                .as("nem a confirmação de reenvio substitui o consentimento").isInstanceOf(WhatsAppConsentRequiredException.class);

        assertThat(sender.calls()).isZero();
        assertThat(store.records).isEmpty();
    }

    @Test
    void theOrderStatusIsCheckedBeforeTheConsent() {
        givenOrderWithoutConsent(OrderStatus.PREPARING, PHONE);

        assertThatThrownBy(() -> useCase.execute(CODE, false, "ana")).isInstanceOf(OrderNotReadyForNotificationException.class);
    }

    @Test
    void aRevokedNumberIsNeverNotifiedInAnyOrder() {
        optOuts.optOut(WhatsAppPhoneKeyForTests.of(PHONE), clock.instant(), WhatsAppOptOutSource.CUSTOMER_REPLY, null, null);

        assertThatThrownBy(() -> useCase.execute(CODE, false, "ana")).isInstanceOf(WhatsAppConsentRevokedException.class);
        assertThatThrownBy(() -> useCase.execute(CODE, true, "ana")).isInstanceOf(WhatsAppConsentRevokedException.class);

        assertThat(sender.calls()).isZero();
        assertThat(store.records).isEmpty();
    }

    @Test
    void theRevocationMatchesTheSameNumberRegardlessOfTheNinthDigitAndTheCountryCode() {
        // o webhook da Meta pode trazer o celular sem o nono dígito: 55 + 21 + 99998888
        optOuts.optOut(WhatsAppPhoneKey.fromWaId("552199998888"), clock.instant(), WhatsAppOptOutSource.CUSTOMER_REPLY, null, null);

        assertThatThrownBy(() -> useCase.execute(CODE, false, "ana")).isInstanceOf(WhatsAppConsentRevokedException.class);
        assertThat(sender.calls()).isZero();
    }

    @Test
    void aRevocationArrivingAfterTheReservationStopsTheSendAndReleasesTheReservation() {
        optOuts.script(false, true); // 1ª leitura: pode enviar; 2ª (depois da reserva): revogado

        assertThatThrownBy(() -> useCase.execute(CODE, false, "ana")).isInstanceOf(WhatsAppConsentRevokedException.class);

        assertThat(sender.calls()).isZero();
        ReadyNotification stored = store.records.get(CODE);
        assertThat(stored.getState()).isEqualTo(ReadyNotificationState.REJECTED);
        assertThat(stored.getFailureCode()).isEqualTo("CONSENT_REVOKED");
    }

    @Test
    void ifTheRevocationRegistryCannotBeReadNothingIsSent() {
        optOuts.failReads = true;

        assertThatThrownBy(() -> useCase.execute(CODE, false, "ana")).isInstanceOf(IllegalStateException.class);

        assertThat(sender.calls()).isZero();
        assertThat(store.records).isEmpty();
    }

    @Test
    void whenWhatsAppIsDisabledTheConsentIsNotEvenLookedAt() {
        sender.enabled = false;
        givenOrderWithoutConsent(OrderStatus.READY, PHONE);

        assertThatThrownBy(() -> useCase.execute(CODE, false, "ana")).isInstanceOf(WhatsAppDisabledException.class);
    }

    // ---------- pré-condições: nada é reservado nem enviado ----------

    @Test
    void unknownOrderIsNotFound() {
        assertThatThrownBy(() -> useCase.execute("PM-NOPE0000", false, "ana"))
                .isInstanceOf(OrderNotFoundException.class);

        assertThat(sender.calls()).isZero();
        assertThat(store.records).isEmpty();
    }

    @Test
    void orderWithoutPhoneIsRefusedWithoutInventingANumber() {
        givenOrder(OrderStatus.READY, null);

        assertThatThrownBy(() -> useCase.execute(CODE, false, "ana")).isInstanceOf(PhoneNumberNotAvailableException.class);

        assertThat(sender.calls()).isZero();
        assertThat(store.records).isEmpty();
    }

    @Test
    void blankOrMalformedPhonesAreRefused() {
        for (String phone : new String[]{"", "   ", "123", "123456789012345"}) {
            givenOrder(OrderStatus.READY, phone);
            assertThatThrownBy(() -> useCase.execute(CODE, false, "ana"))
                    .as("telefone: '" + phone + "'").isInstanceOf(PhoneNumberNotAvailableException.class);
        }
        assertThat(sender.calls()).isZero();
    }

    @Test
    void onlyAReadyOrderCanBeNotified() {
        for (OrderStatus status : OrderStatus.values()) {
            if (status == OrderStatus.READY) {
                continue;
            }
            givenOrder(status, PHONE);
            assertThatThrownBy(() -> useCase.execute(CODE, false, "ana"))
                    .as("status " + status).isInstanceOf(OrderNotReadyForNotificationException.class);
        }
        assertThat(sender.calls()).isZero();
        assertThat(store.records).isEmpty();
    }

    // ---------- caminho feliz ----------

    @Test
    void acceptedMessageIsRecordedAsAcceptedWithTheProviderId() {
        sender.respondWith("wamid.OK");

        useCase.execute(CODE, false, "ana");

        ReadyNotification stored = store.records.get(CODE);
        assertThat(stored.getState()).isEqualTo(ReadyNotificationState.ACCEPTED);
        assertThat(stored.getProviderMessageId()).isEqualTo("wamid.OK");
        assertThat(stored.getFinishedAt()).isEqualTo(clock.instant());
        assertThat(stored.getAttempts()).isEqualTo(1);
        assertThat(sender.lastPhone).isEqualTo(PHONE);
        assertThat(sender.lastName).as("só o primeiro nome vai para o provedor").isEqualTo("Maria");
        assertThat(sender.lastOrderCode).isEqualTo(CODE);
    }

    @Test
    void confirmingAResendWhenThereIsNothingToConfirmDoesNotLeaveAConfirmationTrace() {
        useCase.execute(CODE, true, "ana");

        assertThat(store.records.get(CODE).getResendConfirmedBy()).isNull();
    }

    // ---------- reenvio: nunca automático ----------

    @Test
    void aSecondRequestAfterAcceptanceNeedsExplicitConfirmationAndSendsNothing() {
        useCase.execute(CODE, false, "ana");

        assertThatThrownBy(() -> useCase.execute(CODE, false, "ana"))
                .isInstanceOf(ReadyNotificationConfirmationRequiredException.class);

        assertThat(sender.calls()).isEqualTo(1);
    }

    @Test
    void aConfirmedResendAfterAcceptanceSendsAgainAndRecordsWhoConfirmed() {
        useCase.execute(CODE, false, "ana");

        useCase.execute(CODE, true, "joao");

        assertThat(sender.calls()).isEqualTo(2);
        ReadyNotification stored = store.records.get(CODE);
        assertThat(stored.getAttempts()).isEqualTo(2);
        assertThat(stored.getResendConfirmedBy()).isEqualTo("joao");
        assertThat(stored.getResendConfirmedAt()).isNotNull();
    }

    @Test
    void providerRejectionIsPropagatedRecordedAndMayBeRetriedWithoutConfirmation() {
        WhatsAppMessageRejectedException rejection = new WhatsAppMessageRejectedException("131047");
        sender.failWith(rejection);

        assertThatThrownBy(() -> useCase.execute(CODE, false, "ana")).isSameAs(rejection);

        ReadyNotification stored = store.records.get(CODE);
        assertThat(stored.getState()).isEqualTo(ReadyNotificationState.REJECTED);
        assertThat(stored.getFailureCode()).isEqualTo("131047");
        assertThat(stored.getProviderMessageId()).isNull();

        sender.respondWith("wamid.RETRY");
        useCase.execute(CODE, false, "ana");
        assertThat(store.records.get(CODE).getState()).isEqualTo(ReadyNotificationState.ACCEPTED);
        assertThat(store.records.get(CODE).getAttempts()).isEqualTo(2);
    }

    @Test
    void anUnconfirmedResultIsPropagatedAndNeverRetriedAutomatically() {
        sender.failWith(new WhatsAppResultUnknownException("TIMEOUT", true));

        assertThatThrownBy(() -> useCase.execute(CODE, false, "ana")).isInstanceOf(WhatsAppResultUnknownException.class);

        ReadyNotification stored = store.records.get(CODE);
        assertThat(stored.getState()).isEqualTo(ReadyNotificationState.UNKNOWN);
        assertThat(stored.getFailureCode()).isEqualTo("TIMEOUT");

        // nem logo depois, nem muito depois: sem confirmação explícita, nunca reenvia
        for (Duration wait : new Duration[]{Duration.ZERO, Duration.ofMinutes(10), Duration.ofDays(2)}) {
            clock.advance(wait);
            sender.respondWith("wamid.NEVER");
            assertThatThrownBy(() -> useCase.execute(CODE, false, "ana"))
                    .as("após " + wait).isInstanceOf(ReadyNotificationConfirmationRequiredException.class);
        }
        assertThat(sender.calls()).isEqualTo(1);
    }

    @Test
    void anUnconfirmedResultCanBeResentOnlyWithExplicitConfirmation() {
        sender.failWith(new WhatsAppResultUnknownException("HTTP_503", false));
        assertThatThrownBy(() -> useCase.execute(CODE, false, "ana")).isInstanceOf(WhatsAppResultUnknownException.class);

        sender.respondWith("wamid.CONFIRMED");
        useCase.execute(CODE, true, "joao");

        ReadyNotification stored = store.records.get(CODE);
        assertThat(stored.getState()).isEqualTo(ReadyNotificationState.ACCEPTED);
        assertThat(stored.getResendConfirmedBy()).isEqualTo("joao");
        assertThat(sender.calls()).isEqualTo(2);
    }

    @Test
    void anUnexpectedProviderFailureIsRecordedAsUnconfirmed() {
        sender.failWith(new IllegalStateException("boom"));

        assertThatThrownBy(() -> useCase.execute(CODE, false, "ana")).isInstanceOf(IllegalStateException.class);

        assertThat(store.records.get(CODE).getState()).isEqualTo(ReadyNotificationState.UNKNOWN);
        assertThat(store.records.get(CODE).getFailureCode()).isEqualTo("UNEXPECTED_ERROR");
    }

    // ---------- reserva em andamento / abandonada ----------

    @Test
    void aFreshReservationBlocksEvenAConfirmedRequest() {
        store.records.put(CODE, new ReadyNotification(CODE, ReadyNotificationState.SENDING, "other", clock.instant().minusSeconds(5),
                null, null, null, 1, null, null));

        assertThatThrownBy(() -> useCase.execute(CODE, true, "joao")).isInstanceOf(ReadyNotificationConflictException.class);

        assertThat(sender.calls()).isZero();
    }

    @Test
    void anAbandonedReservationMayHaveSentSoItNeedsConfirmation() {
        store.records.put(CODE, new ReadyNotification(CODE, ReadyNotificationState.SENDING, "crashed", clock.instant().minusSeconds(300),
                null, null, null, 1, null, null));

        assertThatThrownBy(() -> useCase.execute(CODE, false, "ana"))
                .isInstanceOf(ReadyNotificationConfirmationRequiredException.class);
        assertThat(sender.calls()).isZero();

        useCase.execute(CODE, true, "ana");
        assertThat(sender.calls()).isEqualTo(1);
    }

    @Test
    void losingTheAtomicReservationSendsNothing() {
        store.forceClaimLoss = true;

        assertThatThrownBy(() -> useCase.execute(CODE, false, "ana")).isInstanceOf(ReadyNotificationConflictException.class);

        assertThat(sender.calls()).isZero();
    }

    // ---------- persistência do resultado ----------

    @Test
    void whenTheProviderAcceptsButTheOutcomeCannotBeStoredTheInconsistencyIsReportedNotHidden() {
        store.failFinish = Integer.MAX_VALUE;

        assertThatThrownBy(() -> useCase.execute(CODE, false, "ana")).isInstanceOf(ReadyNotificationNotRecordedException.class);

        assertThat(sender.calls()).isEqualTo(1);
        // o registro segue "em envio": nada reenvia sozinho
        assertThat(store.records.get(CODE).getState()).isEqualTo(ReadyNotificationState.SENDING);
    }

    @Test
    void afterAnUnrecordedAcceptanceNothingIsResentWithinTheLeaseNorWithoutConfirmationAfterIt() {
        store.failFinish = Integer.MAX_VALUE;
        assertThatThrownBy(() -> useCase.execute(CODE, false, "ana")).isInstanceOf(ReadyNotificationNotRecordedException.class);
        store.failFinish = 0;

        assertThatThrownBy(() -> useCase.execute(CODE, true, "joao")).isInstanceOf(ReadyNotificationConflictException.class);
        clock.advance(Duration.ofSeconds(61));
        assertThatThrownBy(() -> useCase.execute(CODE, false, "ana"))
                .isInstanceOf(ReadyNotificationConfirmationRequiredException.class);

        assertThat(sender.calls()).isEqualTo(1);
    }

    @Test
    void aSingleTransientFailureWhenStoringTheOutcomeIsRetriedAndTheSendSucceeds() {
        store.failFinish = 1;

        useCase.execute(CODE, false, "ana");

        assertThat(store.records.get(CODE).getState()).isEqualTo(ReadyNotificationState.ACCEPTED);
        assertThat(store.finishCalls.get()).isEqualTo(2);
    }

    @Test
    void whenTheProviderRejectsAndStoringFailsTheProviderErrorStillReachesTheCaller() {
        WhatsAppMessageRejectedException rejection = new WhatsAppMessageRejectedException("190");
        sender.failWith(rejection);
        store.failFinish = Integer.MAX_VALUE;

        assertThatThrownBy(() -> useCase.execute(CODE, false, "ana")).isSameAs(rejection);

        // conservador: sem registro do desfecho, o envio fica bloqueado até alguém confirmar
        assertThat(store.records.get(CODE).getState()).isEqualTo(ReadyNotificationState.SENDING);
    }

    // ---------- estado do pedido muda durante o envio ----------

    @Test
    void ifTheOrderLeavesReadyAfterTheReservationNothingIsSentAndTheReservationIsReleased() {
        List<OrderStatus> sequence = new ArrayList<>(List.of(OrderStatus.READY, OrderStatus.DELIVERED));
        orders.put(CODE, () -> Order.builder().orderCode(CODE).phoneNumber(PHONE).orderType(OrderType.TAKEAWAY).whatsappConsent(CONSENT)
                .status(sequence.size() > 1 ? sequence.remove(0) : sequence.get(0)).build());

        assertThatThrownBy(() -> useCase.execute(CODE, false, "ana")).isInstanceOf(OrderNotReadyForNotificationException.class);

        assertThat(sender.calls()).isZero();
        ReadyNotification stored = store.records.get(CODE);
        assertThat(stored.getState()).isEqualTo(ReadyNotificationState.REJECTED);
        assertThat(stored.getFailureCode()).isEqualTo("ORDER_NO_LONGER_READY");
    }

    // ---------- evidência de consentimento íntegra ----------

    private void givenOrderWithConsent(OrderType type, WhatsAppConsent consent) {
        Order order = Order.builder().orderCode(CODE).status(OrderStatus.READY).phoneNumber(PHONE)
                .customerName("Maria Silva Santos").orderType(type).whatsappConsent(consent).build();
        orders.put(CODE, () -> order);
    }

    @Test
    void aConsentThatIsNotIntactEvidenceNeverAuthorizesAnythingWhateverTheScreenAsked() {
        Instant at = Instant.parse("2026-11-06T11:00:00Z");
        WhatsAppConsent[] broken = {
                new WhatsAppConsent(null, WhatsAppConsent.SOURCE_CUSTOMER_APP, WhatsAppConsent.TEXT_VERSION_V1),
                new WhatsAppConsent(at, null, WhatsAppConsent.TEXT_VERSION_V1),
                new WhatsAppConsent(at, "IMPORT_MANUAL", WhatsAppConsent.TEXT_VERSION_V1),
                new WhatsAppConsent(at, WhatsAppConsent.SOURCE_CUSTOMER_APP, null),
                new WhatsAppConsent(at, WhatsAppConsent.SOURCE_CUSTOMER_APP, "v0"),
                new WhatsAppConsent(at, WhatsAppConsent.SOURCE_CUSTOMER_APP, "v1; drop"),
        };
        for (WhatsAppConsent consent : broken) {
            givenOrderWithConsent(OrderType.TAKEAWAY, consent);

            assertThatThrownBy(() -> useCase.execute(CODE, false, "ana")).isInstanceOf(WhatsAppConsentRequiredException.class);
            assertThatThrownBy(() -> useCase.execute(CODE, true, "ana")).isInstanceOf(WhatsAppConsentRequiredException.class);
        }

        assertThat(sender.calls()).isZero();
        assertThat(store.records).isEmpty();
    }

    @Test
    void aConsentOnAnOrderThatIsNotTakeawayOrHasNoTypeFailsSafe() {
        for (OrderType type : new OrderType[]{OrderType.DINE_IN, null}) {
            givenOrderWithConsent(type, CONSENT);

            assertThatThrownBy(() -> useCase.execute(CODE, false, "ana")).isInstanceOf(WhatsAppConsentRequiredException.class);
        }

        assertThat(sender.calls()).isZero();
        assertThat(store.records).isEmpty();
    }

    @Test
    void intactEvidenceOnATakeawayOrderIsSent() {
        givenOrderWithConsent(OrderType.TAKEAWAY, CONSENT);

        useCase.execute(CODE, false, "ana");

        assertThat(sender.calls()).isEqualTo(1);
    }

    // ---------- falhas nas últimas conferências ----------

    @Test
    void ifTheRevocationRegistryFailsAfterTheReservationNothingIsSentAndTheReservationIsReleasedForANewAttempt() {
        optOuts.script(false);
        optOuts.failReadsAfterScript = true;

        assertThatThrownBy(() -> useCase.execute(CODE, false, "ana")).isInstanceOf(IllegalStateException.class);

        assertThat(sender.calls()).isZero();
        ReadyNotification stored = store.records.get(CODE);
        assertThat(stored.getState()).isEqualTo(ReadyNotificationState.REJECTED);
        assertThat(stored.getFailureCode()).isEqualTo("OPT_OUT_CHECK_FAILED");

        optOuts.failReads = false;
        optOuts.failReadsAfterScript = false;
        useCase.execute(CODE, false, "ana");
        assertThat(sender.calls()).as("nada saiu antes, então reenviar não pede confirmação").isEqualTo(1);
    }

    @Test
    void ifTheOrderCannotBeReReadAfterTheReservationNothingIsSentAndTheReservationIsReleasedForANewAttempt() {
        AtomicInteger reads = new AtomicInteger();
        orders.put(CODE, () -> {
            if (reads.incrementAndGet() >= 2 && reads.get() <= 3) {
                throw new IllegalStateException("mongo indisponível");
            }
            return Order.builder().orderCode(CODE).status(OrderStatus.READY).phoneNumber(PHONE).customerName("Maria Silva Santos")
                    .orderType(OrderType.TAKEAWAY).whatsappConsent(CONSENT).build();
        });

        assertThatThrownBy(() -> useCase.execute(CODE, false, "ana")).isInstanceOf(IllegalStateException.class);

        assertThat(sender.calls()).isZero();
        assertThat(store.records.get(CODE).getState()).isEqualTo(ReadyNotificationState.REJECTED);
        assertThat(store.records.get(CODE).getFailureCode()).isEqualTo("ORDER_RECHECK_FAILED");
    }

    // ---------- revogação concorrente (determinística) ----------

    @Test
    void aRevocationDuringTheProviderCallCannotUndoThatSendButBlocksEveryLaterOne() throws Exception {
        CountDownLatch inProvider = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        sender.onSend(() -> {
            inProvider.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        });
        ExecutorService pool = Executors.newSingleThreadExecutor();
        Future<?> inFlight = pool.submit(() -> useCase.execute(CODE, false, "ana"));
        assertThat(inProvider.await(10, TimeUnit.SECONDS)).isTrue();

        // o cliente revoga com a chamada ao provedor já em andamento (limite real: a mensagem já saiu)
        optOuts.optOut(WhatsAppPhoneKey.fromNational(PHONE), clock.instant(), WhatsAppOptOutSource.CUSTOMER_REPLY, null, null);
        release.countDown();
        inFlight.get(10, TimeUnit.SECONDS);
        pool.shutdownNow();

        assertThat(sender.calls()).isEqualTo(1);
        assertThat(store.records.get(CODE).getState()).isEqualTo(ReadyNotificationState.ACCEPTED);
        assertThatThrownBy(() -> useCase.execute(CODE, true, "ana")).isInstanceOf(WhatsAppConsentRevokedException.class);
        assertThat(sender.calls()).as("nenhum reenvio depois da revogação, nem com confirmação").isEqualTo(1);
    }

    @Test
    void aRevocationSeenByTheFinalCheckStopsEveryConcurrentRequest() throws Exception {
        int threads = 8;
        // cada requisição lê "pode enviar" na primeira conferência e já enxerga a revogação na última
        optOuts.revokedFromSecondReadOfEachThread = true;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Throwable>> results = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            results.add(pool.submit(() -> {
                start.await();
                try {
                    useCase.execute(CODE, false, "ana");
                    return null;
                } catch (Throwable t) {
                    return t;
                }
            }));
        }
        start.countDown();
        int sent = 0;
        for (Future<Throwable> result : results) {
            if (result.get(10, TimeUnit.SECONDS) == null) {
                sent++;
            }
        }
        pool.shutdownNow();

        assertThat(sent).isZero();
        assertThat(sender.calls()).isZero();
    }

    // ---------- concorrência real ----------

    @Test
    void manyConcurrentRequestsSendExactlyOneMessage() throws Exception {
        int threads = 12;
        sender.holdUntil(new CountDownLatch(1));
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        ConcurrentLinkedQueue<Throwable> failures = new ConcurrentLinkedQueue<>();
        AtomicInteger successes = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                start.await();
                try {
                    useCase.execute(CODE, false, "ana");
                    successes.incrementAndGet();
                } catch (Throwable t) {
                    failures.add(t);
                }
                return null;
            }));
        }
        start.countDown();
        // espera os perdedores terminarem enquanto o vencedor ainda está "falando com o provedor"
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (failures.size() < threads - 1 && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        sender.release();
        for (Future<?> future : futures) {
            future.get(10, TimeUnit.SECONDS);
        }
        pool.shutdownNow();

        assertThat(sender.calls()).isEqualTo(1);
        assertThat(successes.get()).isEqualTo(1);
        assertThat(failures).hasSize(threads - 1)
                .allSatisfy(t -> assertThat(t).isInstanceOfAny(
                        ReadyNotificationConflictException.class, ReadyNotificationConfirmationRequiredException.class));
        assertThat(store.records.get(CODE).getState()).isEqualTo(ReadyNotificationState.ACCEPTED);
    }

    // ---------- dublês ----------

    /** Mesma chave que o código de produção usa (DDD + 8 últimos dígitos). */
    private static final class WhatsAppPhoneKeyForTests {
        static String of(String national) {
            return WhatsAppPhoneKey.fromNational(national);
        }
    }

    private static final class FakeOptOutStore implements WhatsAppOptOutStore {
        private final Set<String> keys = new HashSet<>();
        private final java.util.ArrayDeque<Boolean> scripted = new java.util.ArrayDeque<>();
        volatile boolean failReads;
        volatile boolean failReadsAfterScript;
        volatile boolean revokedFromSecondReadOfEachThread;
        private final ThreadLocal<Integer> readsInThisThread = ThreadLocal.withInitial(() -> 0);

        void script(Boolean... answers) {
            scripted.addAll(java.util.List.of(answers));
        }

        @Override
        public synchronized boolean isOptedOut(String phoneKey) {
            if (failReads) {
                throw new IllegalStateException("mongo indisponível");
            }
            if (!scripted.isEmpty()) {
                return scripted.poll();
            }
            if (failReadsAfterScript) {
                throw new IllegalStateException("mongo indisponível");
            }
            if (revokedFromSecondReadOfEachThread) {
                int n = readsInThisThread.get() + 1;
                readsInThisThread.set(n);
                return n >= 2;
            }
            return keys.contains(phoneKey);
        }

        @Override
        public synchronized void optOut(String phoneKey, Instant at, WhatsAppOptOutSource source, String recordedBy, String orderCode) {
            keys.add(phoneKey);
        }
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        synchronized void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public synchronized Instant instant() {
            return now;
        }
    }

    private static final class FakeSender implements WhatsAppMessageSender {
        private final AtomicInteger calls = new AtomicInteger();
        private volatile String id = "wamid.DEFAULT";
        private volatile RuntimeException failure;
        private volatile CountDownLatch hold;
        private volatile Runnable duringSend;
        volatile String lastPhone;
        volatile String lastName;
        volatile String lastOrderCode;
        volatile boolean enabled = true;

        void respondWith(String id) {
            this.id = id;
            this.failure = null;
        }

        void failWith(RuntimeException failure) {
            this.failure = failure;
        }

        void holdUntil(CountDownLatch latch) {
            this.hold = latch;
        }

        void release() {
            hold.countDown();
        }

        void onSend(Runnable action) {
            this.duringSend = action;
        }

        int calls() {
            return calls.get();
        }

        @Override
        public boolean isEnabled() {
            return enabled;
        }

        @Override
        public String sendOrderReady(String phoneNumber, String customerName, String orderCode) {
            calls.incrementAndGet();
            lastPhone = phoneNumber;
            lastName = customerName;
            lastOrderCode = orderCode;
            if (duringSend != null) {
                duringSend.run();
            }
            if (hold != null) {
                try {
                    hold.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
            if (failure != null) {
                throw failure;
            }
            return id;
        }
    }

    /** Reproduz a regra do banco: reserva e desfecho atômicos (synchronized), com o mesmo filtro do adaptador Mongo. */
    private static final class InMemoryStore implements ReadyNotificationStore {
        final Map<String, ReadyNotification> records = new HashMap<>();
        final AtomicInteger finishCalls = new AtomicInteger();
        volatile boolean forceClaimLoss;
        volatile int failFinish;

        @Override
        public synchronized Optional<ReadyNotification> find(String orderCode) {
            return Optional.ofNullable(records.get(orderCode));
        }

        @Override
        public synchronized boolean claim(String orderCode, String claimId, Instant now, Duration lease,
                                          boolean resendConfirmed, String confirmedBy) {
            if (forceClaimLoss) {
                return false;
            }
            ReadyNotification current = records.get(orderCode);
            boolean eligible = current == null
                    || current.getState() == ReadyNotificationState.REJECTED
                    || (resendConfirmed && (current.getState() == ReadyNotificationState.ACCEPTED
                        || current.getState() == ReadyNotificationState.UNKNOWN
                        || (current.getState() == ReadyNotificationState.SENDING
                            && current.getClaimedAt().isBefore(now.minus(lease)))));
            if (!eligible) {
                return false;
            }
            int attempts = current == null ? 1 : current.getAttempts() + 1;
            records.put(orderCode, new ReadyNotification(orderCode, ReadyNotificationState.SENDING, claimId, now, null, null, null,
                    attempts,
                    resendConfirmed ? confirmedBy : (current == null ? null : current.getResendConfirmedBy()),
                    resendConfirmed ? now : (current == null ? null : current.getResendConfirmedAt())));
            return true;
        }

        @Override
        public synchronized boolean finish(String orderCode, String claimId, ReadyNotificationState state,
                                           String providerMessageId, String failureCode, Instant now) {
            finishCalls.incrementAndGet();
            if (failFinish > 0) {
                failFinish--;
                throw new IllegalStateException("mongo indisponível");
            }
            ReadyNotification current = records.get(orderCode);
            if (current == null || !claimId.equals(current.getClaimId()) || current.getState() != ReadyNotificationState.SENDING) {
                return false;
            }
            records.put(orderCode, new ReadyNotification(orderCode, state, claimId, current.getClaimedAt(), now,
                    providerMessageId, failureCode, current.getAttempts(), current.getResendConfirmedBy(),
                    current.getResendConfirmedAt()));
            return true;
        }
    }
}
