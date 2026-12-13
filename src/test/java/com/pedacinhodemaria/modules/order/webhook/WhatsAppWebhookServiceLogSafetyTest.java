package com.pedacinhodemaria.modules.order.webhook;

import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.domain.OrderType;
import com.pedacinhodemaria.modules.order.domain.ReadyNotification;
import com.pedacinhodemaria.modules.order.domain.ReadyNotificationState;
import com.pedacinhodemaria.modules.order.domain.WhatsAppConsent;
import com.pedacinhodemaria.modules.order.domain.WhatsAppDeliveryStatus;
import com.pedacinhodemaria.modules.order.domain.WhatsAppOptOutSource;
import com.pedacinhodemaria.modules.order.repository.OrderRepository;
import com.pedacinhodemaria.modules.order.service.DeliveryStatusStore;
import com.pedacinhodemaria.modules.order.service.PhoneNumberNormalizer;
import com.pedacinhodemaria.modules.order.service.ReadyNotificationStore;
import com.pedacinhodemaria.modules.order.service.SendOrderReadyWhatsAppMessageUseCase;
import com.pedacinhodemaria.modules.order.service.WhatsAppLogFields;
import com.pedacinhodemaria.modules.order.service.WhatsAppMessageSender;
import com.pedacinhodemaria.modules.order.service.WhatsAppOptOutStore;
import com.pedacinhodemaria.modules.order.webhook.WhatsAppWebhookService.Outcome;
import com.pedacinhodemaria.testsupport.logging.LogCapture;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Logs do webhook da Meta sem telefone, wa_id, texto da conversa, código completo, wamid ou exceção anexada, e com a
 * mesma referência de mensagem (mref) que o envio registrou. Valores todos fictícios.
 */
class WhatsAppWebhookServiceLogSafetyTest {

    private static final String SECRET = "app-secret-ficticio-0001-aaaaaaaa";
    private static final String CODE = "PM-K7R2M9QX";
    private static final String MASKED = "PM-*****9QX";
    private static final String PHONE = "11987654321";
    private static final String WA_ID = "5511987654321";
    private static final String WAMID = "wamid.HBgNNTUxMTk4NzY1NDMyMRUCABIYFDNBRkFLRUZBS0VGQUtFRkFLRQA=";
    private static final String INFRA_MESSAGE = "E11000 dup key: { _id: \"" + PHONE + "\" } cluster0.segredo.mongodb.net "
            + CODE + " " + WAMID + " " + WA_ID + " " + SECRET;
    private static final Instant NOW = Instant.parse("2026-11-09T12:00:00Z");
    private static final Pattern MREF = Pattern.compile("mref=(\\S+)");

    private final Deliveries deliveries = new Deliveries();
    private final OptOuts optOuts = new OptOuts();
    private final WhatsAppLogFields fields = WhatsAppLogFields.fromAppSecret(SECRET);

    private WhatsAppWebhookService service(String appSecret) {
        return new WhatsAppWebhookService(deliveries, optOuts, Clock.fixed(NOW, ZoneOffset.UTC), appSecret);
    }

    private static byte[] statuses(String... statusJson) {
        return ("{\"object\":\"whatsapp_business_account\",\"entry\":[{\"changes\":[{\"field\":\"messages\",\"value\":{\"statuses\":["
                + String.join(",", statusJson) + "]}}]}]}").getBytes(StandardCharsets.UTF_8);
    }

    private static String status(String id, String status, String order) {
        return "{\"id\":\"" + id + "\",\"status\":\"" + status + "\",\"timestamp\":\"1762690000\",\"biz_opaque_callback_data\":\""
                + order + "\",\"recipient_id\":\"" + WA_ID + "\"}";
    }

    private static byte[] reply(String from, String body) {
        return ("{\"object\":\"whatsapp_business_account\",\"entry\":[{\"changes\":[{\"field\":\"messages\",\"value\":{"
                + "\"contacts\":[{\"wa_id\":\"" + from + "\",\"profile\":{\"name\":\"Maria\"}}],\"messages\":[{\"from\":\""
                + from + "\",\"type\":\"text\",\"text\":{\"body\":\"" + body + "\"}}]}}]}]}").getBytes(StandardCharsets.UTF_8);
    }

    private static void assertLogsAreSafe(LogCapture capture) {
        capture.assertNoneContain(CODE, PHONE, WA_ID, WAMID, SECRET, "PARAR", "Maria", "E11000", "cluster0", "segredo",
                "\r", "\n");
        capture.assertNoThrowable();
    }

    private static List<String> lines(LogCapture capture, String event) {
        return capture.messages().stream().filter(m -> m.startsWith(event + " ") || m.equals(event)).toList();
    }

    @Test
    void aFailedStatusWriteAsksForRedeliveryAndLogsOnlySafeFields() {
        deliveries.failure = new IllegalStateException(INFRA_MESSAGE, new RuntimeException(INFRA_MESSAGE));
        try (LogCapture capture = LogCapture.of(WhatsAppWebhookService.class)) {
            assertThat(service(SECRET).process(statuses(status(WAMID, "delivered", CODE)))).isEqualTo(Outcome.RETRY_LATER);

            assertThat(lines(capture, "WHATSAPP_WEBHOOK_STATUS_NOT_STORED")).singleElement().asString()
                    .contains("order=" + MASKED).contains("mref=" + fields.messageRef(WAMID)).contains("status=DELIVERED")
                    .contains("phase=WEBHOOK_STATUS").contains("errorType=IllegalStateException@");
            assertLogsAreSafe(capture);
        }
    }

    @Test
    void aFailedOptOutWriteAsksForRedeliveryWithoutLoggingTheNumberTheTextOrTheException() {
        optOuts.failure = new IllegalStateException(INFRA_MESSAGE);
        try (LogCapture capture = LogCapture.of(WhatsAppWebhookService.class)) {
            assertThat(service(SECRET).process(reply(WA_ID, "PARAR"))).isEqualTo(Outcome.RETRY_LATER);

            assertThat(lines(capture, "WHATSAPP_WEBHOOK_OPT_OUT_NOT_STORED")).singleElement().asString()
                    .contains("phase=WEBHOOK_OPT_OUT").contains("errorType=IllegalStateException@");
            assertLogsAreSafe(capture);
        }
    }

    @Test
    void aRecordedOptOutLogsOnlyCounters() {
        try (LogCapture capture = LogCapture.of(WhatsAppWebhookService.class)) {
            assertThat(service(SECRET).process(reply(WA_ID, "PARAR"))).isEqualTo(Outcome.OK);

            assertThat(optOuts.keys).hasSize(1);
            assertThat(capture.messages()).singleElement().asString().startsWith("WHATSAPP_WEBHOOK_PROCESSED ").contains("optOuts=1");
            assertLogsAreSafe(capture);
        }
    }

    @Test
    void unmatchedEventsAreLoggedWithTheMessageReferenceAndMatchedOnesAreNot() {
        deliveries.results.put("wamid.CONHECIDO", DeliveryStatusStore.Result.APPLIED);
        deliveries.results.put("wamid.REPETIDO", DeliveryStatusStore.Result.DUPLICATE_OR_STALE);
        deliveries.results.put("wamid.PENDENTE", DeliveryStatusStore.Result.PENDING_ATTEMPT);
        try (LogCapture capture = LogCapture.of(WhatsAppWebhookService.class)) {
            Outcome outcome = service(SECRET).process(statuses(status(WAMID, "delivered", CODE),
                    status("wamid.CONHECIDO", "read", CODE), status("wamid.REPETIDO", "sent", CODE),
                    status("wamid.PENDENTE", "sent", CODE)));

            assertThat(outcome).as("tentativa pendente continua pedindo reentrega").isEqualTo(Outcome.RETRY_LATER);
            List<String> unmatched = lines(capture, "WHATSAPP_WEBHOOK_UNMATCHED");
            assertThat(unmatched).hasSize(2);
            assertThat(unmatched.get(0)).contains("order=" + MASKED).contains("mref=" + fields.messageRef(WAMID))
                    .contains("status=DELIVERED").contains("result=UNKNOWN_MESSAGE");
            assertThat(unmatched.get(1)).contains("mref=" + fields.messageRef("wamid.PENDENTE")).contains("result=PENDING_ATTEMPT");
            assertThat(lines(capture, "WHATSAPP_WEBHOOK_PROCESSED")).singleElement().asString()
                    .contains("applied=1").contains("duplicatesOrStale=1").contains("unknownMessage=1").contains("pendingAttempt=1");
            assertLogsAreSafe(capture);
        }
    }

    @Test
    void aLargeBatchOfUnmatchedEventsDoesNotFloodTheLog() {
        String[] events = new String[300];
        for (int i = 0; i < events.length; i++) {
            events[i] = status("wamid.DESCONHECIDO." + i, "delivered", CODE);
        }
        try (LogCapture capture = LogCapture.of(WhatsAppWebhookService.class)) {
            assertThat(service(SECRET).process(statuses(events))).isEqualTo(Outcome.OK);

            assertThat(lines(capture, "WHATSAPP_WEBHOOK_UNMATCHED")).hasSize(WhatsAppWebhookService.MAX_UNMATCHED_LOG_LINES);
            assertThat(lines(capture, "WHATSAPP_WEBHOOK_PROCESSED")).singleElement().asString().contains("unknownMessage=300");
        }
    }

    @Test
    void withoutAnAppSecretTheReferenceIsExplicitlyUnavailable() {
        try (LogCapture capture = LogCapture.of(WhatsAppWebhookService.class)) {
            service("").process(statuses(status(WAMID, "delivered", CODE)));

            assertThat(lines(capture, "WHATSAPP_WEBHOOK_UNMATCHED")).singleElement().asString()
                    .contains("mref=" + WhatsAppLogFields.UNAVAILABLE);
            assertLogsAreSafe(capture);
        }
    }

    @Test
    void thePreviousConstructorKeepsWorkingWithoutCorrelation() {
        try (LogCapture capture = LogCapture.of(WhatsAppWebhookService.class)) {
            new WhatsAppWebhookService(deliveries, optOuts, Clock.fixed(NOW, ZoneOffset.UTC))
                    .process(statuses(status(WAMID, "delivered", CODE)));

            assertThat(lines(capture, "WHATSAPP_WEBHOOK_UNMATCHED")).singleElement().asString()
                    .contains("mref=" + WhatsAppLogFields.UNAVAILABLE);
        }
    }

    // ---------- correlação envio ↔ webhook ----------

    @Test
    void theSendAndTheWebhookLogTheSameReferenceWhenTheyShareTheAppSecret() {
        assertThat(sendAndReceive(SECRET, SECRET)).allMatch(ref -> ref.equals(fields.messageRef(WAMID)));
    }

    @Test
    void differentOrMissingSecretsNeverProduceAFalseCorrelation() {
        List<String> rotated = sendAndReceive(SECRET, "app-secret-ficticio-0002-bbbbbbbb");
        assertThat(rotated.get(0)).isNotEqualTo(rotated.get(1));

        List<String> missing = sendAndReceive(SECRET, "");
        assertThat(missing.get(1)).isEqualTo(WhatsAppLogFields.UNAVAILABLE);
    }

    /** Envia pelo use case real e entrega o status da mesma mensagem ao webhook; devolve as duas mref registradas. */
    private List<String> sendAndReceive(String sendSecret, String webhookSecret) {
        WhatsAppConsent consent = new WhatsAppConsent(Instant.parse("2026-11-09T11:00:00Z"),
                WhatsAppConsent.SOURCE_CUSTOMER_APP, WhatsAppConsent.TEXT_VERSION_V1);
        Order order = Order.builder().orderCode(CODE).status(OrderStatus.READY).phoneNumber(PHONE).customerName("Maria Silva")
                .orderType(OrderType.TAKEAWAY).whatsappConsent(consent).createdAt(NOW.minus(java.time.Duration.ofHours(1))).build();
        OrderRepository repository = (OrderRepository) Proxy.newProxyInstance(OrderRepository.class.getClassLoader(),
                new Class<?>[]{OrderRepository.class}, (proxy, method, args) -> {
                    if (method.getName().equals("findByOrderCode")) {
                        return Optional.of(order);
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
        WhatsAppMessageSender sender = (phone, name, code) -> WAMID;
        SendOrderReadyWhatsAppMessageUseCase useCase = new SendOrderReadyWhatsAppMessageUseCase(repository,
                new SingleRecordStore(), new OptOuts(), sender, new PhoneNumberNormalizer(), Clock.fixed(NOW, ZoneOffset.UTC),
                sendSecret);

        List<String> refs = new ArrayList<>();
        try (LogCapture sendLog = LogCapture.of(SendOrderReadyWhatsAppMessageUseCase.class);
             LogCapture webhookLog = LogCapture.of(WhatsAppWebhookService.class)) {
            useCase.execute(CODE, false, "ana");
            service(webhookSecret).process(statuses(status(WAMID, "delivered", CODE)));

            refs.add(mref(lines(sendLog, "WHATSAPP_READY_ACCEPTED_BY_API").get(0)));
            refs.add(mref(lines(webhookLog, "WHATSAPP_WEBHOOK_UNMATCHED").get(0)));
            assertLogsAreSafe(sendLog);
            assertLogsAreSafe(webhookLog);
        }
        return refs;
    }

    private static String mref(String line) {
        Matcher matcher = MREF.matcher(line);
        assertThat(matcher.find()).as(line).isTrue();
        return matcher.group(1);
    }

    // ---------- dublês ----------

    private static final class Deliveries implements DeliveryStatusStore {
        final Map<String, Result> results = new HashMap<>();
        volatile RuntimeException failure;

        @Override
        public synchronized Result apply(String orderCode, String providerMessageId, WhatsAppDeliveryStatus status,
                                         Instant eventAt, String errorCode, Instant now, Duration pendingWindow) {
            if (failure != null) {
                throw failure;
            }
            return results.getOrDefault(providerMessageId, Result.UNKNOWN_MESSAGE);
        }
    }

    private static final class OptOuts implements WhatsAppOptOutStore {
        final List<String> keys = new ArrayList<>();
        volatile RuntimeException failure;

        @Override
        public boolean isOptedOut(String phoneKey) {
            return false;
        }

        @Override
        public synchronized void optOut(String phoneKey, Instant at, WhatsAppOptOutSource source, String recordedBy,
                                        String orderCode) {
            if (failure != null) {
                throw failure;
            }
            keys.add(phoneKey);
        }
    }

    private static final class SingleRecordStore implements ReadyNotificationStore {
        private ReadyNotification record;

        @Override
        public synchronized Optional<ReadyNotification> find(String orderCode) {
            return Optional.ofNullable(record);
        }

        @Override
        public synchronized boolean claim(String orderCode, String claimId, Instant now, Duration lease,
                                          boolean resendConfirmed, String confirmedBy) {
            record = new ReadyNotification(orderCode, ReadyNotificationState.SENDING, claimId, now, null, null, null, 1,
                    null, null);
            return true;
        }

        @Override
        public synchronized boolean finish(String orderCode, String claimId, ReadyNotificationState state,
                                           String providerMessageId, String failureCode, Instant now) {
            record = new ReadyNotification(orderCode, state, claimId, record.getClaimedAt(), now, providerMessageId,
                    failureCode, 1, null, null);
            return true;
        }
    }
}
