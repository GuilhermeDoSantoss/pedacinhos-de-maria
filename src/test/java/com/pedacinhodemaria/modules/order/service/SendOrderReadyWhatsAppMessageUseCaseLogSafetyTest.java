package com.pedacinhodemaria.modules.order.service;

import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.domain.OrderType;
import com.pedacinhodemaria.modules.order.domain.ReadyNotification;
import com.pedacinhodemaria.modules.order.domain.ReadyNotificationState;
import com.pedacinhodemaria.modules.order.domain.WhatsAppConsent;
import com.pedacinhodemaria.modules.order.domain.WhatsAppOptOutSource;
import com.pedacinhodemaria.modules.order.repository.OrderRepository;
import com.pedacinhodemaria.shared.exception.OrderNotReadyForNotificationException;
import com.pedacinhodemaria.shared.exception.ReadyNotificationConfirmationRequiredException;
import com.pedacinhodemaria.shared.exception.ReadyNotificationNotRecordedException;
import com.pedacinhodemaria.shared.exception.WhatsAppConsentRequiredException;
import com.pedacinhodemaria.shared.exception.WhatsAppConsentRevokedException;
import com.pedacinhodemaria.testsupport.logging.LogCapture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Os logs do envio do aviso de pedido pronto não revelam dados pessoais nem segredos, inclusive quando as dependências
 * falham com mensagens que os contêm, e as regras do envio continuam as mesmas. Valores todos fictícios.
 */
class SendOrderReadyWhatsAppMessageUseCaseLogSafetyTest {

    private static final String SECRET = "app-secret-ficticio-0001-aaaaaaaa";
    private static final String CODE = "PM-K7R2M9QX";
    private static final String MASKED = "PM-*****9QX";
    private static final String PHONE = "11987654321";
    private static final String PHONE_E164 = "5511987654321";
    private static final String WAMID = "wamid.HBgNNTUxMTk4NzY1NDMyMRUCABIYFDNBRkFLRUZBS0VGQUtFRkFLRQA=";
    private static final String OLD_WAMID = "wamid.HBgNNTUxMTk4NzY1NDMyMRUCABIYFDNBRkFLRUZBS0VGQU9MRA==";
    private static final String HOSTILE_USER = "ana\r\nWHATSAPP_READY_ACCEPTED_BY_API order=FAKE\u001b[31m";
    private static final String INFRA_MESSAGE = "E11000 dup key: { _id: \"" + PHONE + "\" } cluster0.segredo.mongodb.net "
            + CODE + " " + WAMID + " " + SECRET;
    private static final WhatsAppConsent CONSENT = new WhatsAppConsent(
            Instant.parse("2026-11-06T11:00:00Z"), WhatsAppConsent.SOURCE_CUSTOMER_APP, WhatsAppConsent.TEXT_VERSION_V1);

    private final Instant now = Instant.parse("2026-11-06T12:00:00Z");
    private final Store store = new Store();
    private final OptOuts optOuts = new OptOuts();
    private final Sender sender = new Sender();
    private final Map<String, Supplier<Order>> orders = new HashMap<>();
    private final AtomicInteger orderReads = new AtomicInteger();
    private volatile RuntimeException failOrderReadNumber2;
    private final WhatsAppLogFields fields = WhatsAppLogFields.fromAppSecret(SECRET);
    private OrderRepository repository;
    private LogCapture capture;

    @BeforeEach
    void setUp() {
        repository = (OrderRepository) Proxy.newProxyInstance(OrderRepository.class.getClassLoader(),
                new Class<?>[]{OrderRepository.class}, (proxy, method, args) -> {
                    if (method.getName().equals("findByOrderCode")) {
                        if (orderReads.incrementAndGet() == 2 && failOrderReadNumber2 != null) {
                            throw failOrderReadNumber2;
                        }
                        Supplier<Order> supplier = orders.get((String) args[0]);
                        return Optional.ofNullable(supplier == null ? null : supplier.get());
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
        givenOrder(OrderStatus.READY, CONSENT);
        capture = LogCapture.of(SendOrderReadyWhatsAppMessageUseCase.class);
    }

    @AfterEach
    void tearDown() {
        capture.close();
    }

    private SendOrderReadyWhatsAppMessageUseCase useCase(String appSecret) {
        return new SendOrderReadyWhatsAppMessageUseCase(repository, store, optOuts, sender, new PhoneNumberNormalizer(),
                Clock.fixed(now, ZoneOffset.UTC), appSecret);
    }

    private void givenOrder(OrderStatus status, WhatsAppConsent consent) {
        Order order = Order.builder().orderCode(CODE).status(status).phoneNumber(PHONE).customerName("Maria Silva Santos")
                .orderType(OrderType.TAKEAWAY).whatsappConsent(consent).createdAt(now.minus(Duration.ofHours(1))).build();
        orders.put(CODE, () -> order);
    }

    /** Nada sensível em nenhum evento e nenhuma exceção anexada. */
    private void assertLogsAreSafe() {
        capture.assertNoneContain(CODE, PHONE, PHONE_E164, WAMID, OLD_WAMID, SECRET, WhatsAppPhoneKey.fromNational(PHONE),
                "E11000", "cluster0", "segredo", "Maria", "\r", "\n", "\u001b");
        capture.assertNoThrowable();
    }

    private String line(String event) {
        return capture.messages().stream().filter(m -> m.startsWith(event + " ")).findFirst()
                .orElseThrow(() -> new AssertionError("evento ausente: " + event + " em " + capture.messages()));
    }

    // ---------- sucesso e correlação ----------

    @Test
    void anAcceptedSendLogsTheMaskedOrderAndTheMessageReferenceNeverTheIds() {
        sender.id = WAMID;

        useCase(SECRET).execute(CODE, false, "ana");

        String accepted = line("WHATSAPP_READY_ACCEPTED_BY_API");
        assertThat(accepted).contains("order=" + MASKED).contains("mref=" + fields.messageRef(WAMID)).contains("claimId=");
        assertThat(store.records.get(CODE).getProviderMessageId()).as("o banco continua com o id completo").isEqualTo(WAMID);
        assertThat(sender.lastOrderCode).as("o provedor continua recebendo o código completo").isEqualTo(CODE);
        assertLogsAreSafe();
    }

    @Test
    void theRefusalAndTheConfirmationOfAPossiblyExpiredRecordLogOnlyMaskedAndSanitizedFields() {
        Order old = Order.builder().orderCode(CODE).status(OrderStatus.READY).phoneNumber(PHONE)
                .customerName("Maria Silva Santos").orderType(OrderType.TAKEAWAY).whatsappConsent(CONSENT)
                .createdAt(now.minus(Duration.ofDays(45))).build();
        orders.put(CODE, () -> old);
        sender.id = WAMID;

        assertThatThrownBy(() -> useCase(SECRET).execute(CODE, false, "ana"))
                .isInstanceOf(ReadyNotificationConfirmationRequiredException.class);
        assertThat(line("WHATSAPP_READY_REFUSED")).contains("order=" + MASKED)
                .contains("reason=CONFIRMATION_REQUIRED").contains("previousState=RECORD_MAY_HAVE_EXPIRED");

        useCase(SECRET).execute(CODE, true, "joao\r\nFAKE_LOG_LINE");

        assertThat(line("WHATSAPP_READY_RESEND_CONFIRMED")).contains("order=" + MASKED)
                .contains("previousState=RECORD_MAY_HAVE_EXPIRED").doesNotContain("\n").doesNotContain("\r");
        assertLogsAreSafe();
    }

    @Test
    void withoutAnAppSecretTheReferenceIsExplicitlyUnavailableAndTheSendStillHappens() {
        sender.id = WAMID;

        useCase("").execute(CODE, false, "ana");

        assertThat(line("WHATSAPP_READY_ACCEPTED_BY_API")).contains("mref=" + WhatsAppLogFields.UNAVAILABLE);
        assertThat(store.records.get(CODE).getState()).isEqualTo(ReadyNotificationState.ACCEPTED);
        assertLogsAreSafe();
    }

    @Test
    void thePreviousConstructorKeepsWorkingWithoutCorrelation() {
        sender.id = WAMID;

        new SendOrderReadyWhatsAppMessageUseCase(repository, store, optOuts, sender, new PhoneNumberNormalizer(),
                Clock.fixed(now, ZoneOffset.UTC)).execute(CODE, false, "ana");

        assertThat(line("WHATSAPP_READY_ACCEPTED_BY_API")).contains("mref=" + WhatsAppLogFields.UNAVAILABLE);
        assertLogsAreSafe();
    }

    @Test
    void aConfirmedResendLogsTheReferenceOfThePreviousMessageAndASanitizedRequester() {
        store.records.put(CODE, new ReadyNotification(CODE, ReadyNotificationState.ACCEPTED, "claim-antigo",
                now.minusSeconds(600), now.minusSeconds(590), OLD_WAMID, null, 1, null, null));
        sender.id = WAMID;

        useCase(SECRET).execute(CODE, true, HOSTILE_USER);

        String resend = line("WHATSAPP_READY_RESEND_CONFIRMED");
        assertThat(resend).contains("order=" + MASKED).contains("previousMref=" + fields.messageRef(OLD_WAMID))
                .contains("requestedBy=ana??WHATSAPP_READY_ACCEPTED_BY_API_order=FAKE?[31m");
        assertThat(store.records.get(CODE).getResendConfirmedBy()).as("a gravação guarda o valor original")
                .isEqualTo(HOSTILE_USER);
        assertLogsAreSafe();
    }

    // ---------- recusas de negócio (antes da tentativa) ----------

    @Test
    void businessRefusalsLogOnlyTheMaskedOrderAndTheReason() {
        givenOrder(OrderStatus.PREPARING, CONSENT);
        assertThatThrownBy(() -> useCase(SECRET).execute(CODE, false, "ana"))
                .isInstanceOf(OrderNotReadyForNotificationException.class);

        givenOrder(OrderStatus.READY, null);
        assertThatThrownBy(() -> useCase(SECRET).execute(CODE, false, "ana"))
                .isInstanceOf(WhatsAppConsentRequiredException.class);

        givenOrder(OrderStatus.READY, CONSENT);
        optOuts.optedOut = true;
        assertThatThrownBy(() -> useCase(SECRET).execute(CODE, false, "ana"))
                .isInstanceOf(WhatsAppConsentRevokedException.class);

        assertThat(capture.messages()).hasSize(3).allMatch(m -> m.startsWith("WHATSAPP_READY_REFUSED order=" + MASKED + " "));
        assertThat(sender.calls.get()).isZero();
        assertLogsAreSafe();
    }

    @Test
    void aPreviousFailureCodeFromTheDatabaseIsSanitizedBeforeBeingLogged() {
        store.records.put(CODE, new ReadyNotification(CODE, ReadyNotificationState.UNKNOWN, "claim-antigo",
                now.minusSeconds(600), now.minusSeconds(590), null, "TIMEOUT\r\nWHATSAPP_FAKE " + PHONE, 1, null, null));

        assertThatThrownBy(() -> useCase(SECRET).execute(CODE, false, "ana"))
                .isInstanceOf(ReadyNotificationConfirmationRequiredException.class);

        assertThat(line("WHATSAPP_READY_REFUSED")).contains("reason=CONFIRMATION_REQUIRED").contains("previousFailureCode=invalid");
        assertLogsAreSafe();
    }

    // ---------- falhas de infraestrutura: A (antes), B (desconhecido), C (aceita e não gravada) ----------

    @Test
    void aFailedOrderRecheckIsLoggedAsNotSentWithoutTheExceptionAndTheSameExceptionIsRethrown() {
        IllegalStateException failure = new IllegalStateException(INFRA_MESSAGE, new RuntimeException(INFRA_MESSAGE));
        failOrderReadNumber2 = failure;

        assertThatThrownBy(() -> useCase(SECRET).execute(CODE, false, "ana")).isSameAs(failure);

        assertThat(line("WHATSAPP_READY_REFUSED")).contains("order=" + MASKED).contains("reason=ORDER_RECHECK_FAILED")
                .contains("phase=RECHECK").contains("sendState=NOT_SENT").contains("errorType=IllegalStateException@");
        assertThat(sender.calls.get()).isZero();
        assertThat(store.records.get(CODE).getState()).isEqualTo(ReadyNotificationState.REJECTED);
        assertThat(store.records.get(CODE).getFailureCode()).isEqualTo("ORDER_RECHECK_FAILED");
        assertLogsAreSafe();
    }

    @Test
    void aFailedOptOutRecheckIsLoggedAsNotSentWithoutTheException() {
        IllegalStateException failure = new IllegalStateException(INFRA_MESSAGE);
        optOuts.failOnCallNumber2 = failure;

        assertThatThrownBy(() -> useCase(SECRET).execute(CODE, false, "ana")).isSameAs(failure);

        assertThat(line("WHATSAPP_READY_REFUSED")).contains("reason=OPT_OUT_CHECK_FAILED").contains("phase=RECHECK")
                .contains("sendState=NOT_SENT").contains("errorType=IllegalStateException@");
        assertThat(sender.calls.get()).isZero();
        assertThat(store.records.get(CODE).getState()).isEqualTo(ReadyNotificationState.REJECTED);
        assertLogsAreSafe();
    }

    @Test
    void anUnexpectedProviderFailureIsLoggedAsUnknownNeverAsNotSent() {
        IllegalStateException failure = new IllegalStateException(INFRA_MESSAGE);
        sender.failure = failure;

        assertThatThrownBy(() -> useCase(SECRET).execute(CODE, false, "ana")).isSameAs(failure);

        String unknown = line("WHATSAPP_READY_RESULT_UNKNOWN");
        assertThat(unknown).contains("order=" + MASKED).contains("reason=UNEXPECTED_ERROR").contains("phase=PROVIDER_CALL")
                .contains("sendState=UNKNOWN").contains("errorType=IllegalStateException@").doesNotContain("NOT_SENT");
        assertThat(sender.calls.get()).isEqualTo(1);
        assertThat(store.records.get(CODE).getState()).isEqualTo(ReadyNotificationState.UNKNOWN);
        assertLogsAreSafe();
    }

    @Test
    void anAcceptedButUnrecordedMessageKeepsAReferenceForReconciliationWithoutTheId() {
        sender.id = WAMID;
        store.failFinish = new IllegalStateException(INFRA_MESSAGE);

        assertThatThrownBy(() -> useCase(SECRET).execute(CODE, false, "ana"))
                .isInstanceOf(ReadyNotificationNotRecordedException.class);

        assertThat(capture.messages().stream().filter(m -> m.startsWith("WHATSAPP_READY_OUTCOME_NOT_STORED ")))
                .hasSize(2).allMatch(m -> m.contains("order=" + MASKED) && m.contains("phase=RECORD_OUTCOME")
                        && m.contains("errorType=IllegalStateException@"));
        String notRecorded = line("WHATSAPP_READY_ACCEPTED_BUT_NOT_RECORDED");
        assertThat(notRecorded).contains("order=" + MASKED).contains("mref=" + fields.messageRef(WAMID))
                .contains("claimId=" + store.lastClaimId).contains("sendState=ACCEPTED_NOT_RECORDED");
        assertThat(store.records.get(CODE).getState()).as("segue em envio, como antes").isEqualTo(ReadyNotificationState.SENDING);
        assertLogsAreSafe();
    }

    // ---------- dublês ----------

    private static final class Sender implements WhatsAppMessageSender {
        final AtomicInteger calls = new AtomicInteger();
        volatile String id = "wamid.PADRAO";
        volatile RuntimeException failure;
        volatile String lastOrderCode;

        @Override
        public String sendOrderReady(String phoneNumber, String customerName, String orderCode) {
            calls.incrementAndGet();
            lastOrderCode = orderCode;
            if (failure != null) {
                throw failure;
            }
            return id;
        }
    }

    private static final class OptOuts implements WhatsAppOptOutStore {
        final AtomicInteger calls = new AtomicInteger();
        volatile boolean optedOut;
        volatile RuntimeException failOnCallNumber2;

        @Override
        public boolean isOptedOut(String phoneKey) {
            if (calls.incrementAndGet() == 2 && failOnCallNumber2 != null) {
                throw failOnCallNumber2;
            }
            return optedOut;
        }

        @Override
        public void optOut(String phoneKey, Instant at, WhatsAppOptOutSource source, String recordedBy, String orderCode) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class Store implements ReadyNotificationStore {
        final Map<String, ReadyNotification> records = new HashMap<>();
        final List<String> claims = new ArrayList<>();
        volatile RuntimeException failFinish;
        volatile String lastClaimId;

        @Override
        public synchronized Optional<ReadyNotification> find(String orderCode) {
            return Optional.ofNullable(records.get(orderCode));
        }

        @Override
        public synchronized boolean claim(String orderCode, String claimId, Instant now, Duration lease,
                                          boolean resendConfirmed, String confirmedBy) {
            ReadyNotification current = records.get(orderCode);
            int attempts = current == null ? 1 : current.getAttempts() + 1;
            records.put(orderCode, new ReadyNotification(orderCode, ReadyNotificationState.SENDING, claimId, now, null, null,
                    null, attempts, resendConfirmed ? confirmedBy : null, resendConfirmed ? now : null));
            claims.add(claimId);
            lastClaimId = claimId;
            return true;
        }

        @Override
        public synchronized boolean finish(String orderCode, String claimId, ReadyNotificationState state,
                                           String providerMessageId, String failureCode, Instant now) {
            if (failFinish != null && state == ReadyNotificationState.ACCEPTED) {
                throw failFinish;
            }
            ReadyNotification current = records.get(orderCode);
            records.put(orderCode, new ReadyNotification(orderCode, state, claimId, current.getClaimedAt(), now,
                    providerMessageId, failureCode, current.getAttempts(), current.getResendConfirmedBy(),
                    current.getResendConfirmedAt()));
            return true;
        }
    }
}
