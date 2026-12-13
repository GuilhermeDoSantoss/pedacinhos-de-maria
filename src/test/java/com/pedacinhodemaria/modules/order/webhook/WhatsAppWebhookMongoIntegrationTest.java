package com.pedacinhodemaria.modules.order.webhook;

import com.mongodb.ConnectionString;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.pedacinhodemaria.modules.order.domain.ReadyNotification;
import com.pedacinhodemaria.modules.order.domain.ReadyNotificationState;
import com.pedacinhodemaria.modules.order.domain.WhatsAppDeliveryStatus;
import com.pedacinhodemaria.modules.order.service.DeliveryStatusStore.Result;
import com.pedacinhodemaria.modules.order.service.MongoDeliveryStatusStore;
import com.pedacinhodemaria.modules.order.service.MongoReadyNotificationStore;
import com.pedacinhodemaria.modules.order.service.MongoWhatsAppOptOutStore;
import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.SimpleMongoClientDatabaseFactory;
import org.springframework.data.mongodb.core.query.Query;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.IntFunction;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Acompanhamento de entrega e revogação pelo webhook contra um MongoDB REAL e descartável: atualização condicional
 * atômica por id de mensagem e rank, correlação com a tentativa certa, eventos repetidos, atrasados e concorrentes, e
 * a garantia de que o pedido nunca é alterado.
 *
 * Só roda no CI (tag mongo-integration), com as mesmas proteções do ReadyNotificationMongoIntegrationTest: só
 * mongodb:// com todos os hosts em loopback, banco de nome único (wh_it_*) removido ao final, nenhuma credencial lida
 * além da propriedade que o pom já define para o Surefire.
 */
@Tag("mongo-integration")
class WhatsAppWebhookMongoIntegrationTest {

    private static final String URI_PROPERTY = "spring.data.mongodb.uri";
    private static final String DATABASE_PREFIX = "wh_it_";
    private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "::1", "[::1]");
    private static final Duration LEASE = Duration.ofSeconds(60);
    private static final Duration WINDOW = Duration.ofSeconds(120);
    private static final int CONCURRENT_REQUESTS = 12;

    private static MongoClient client;
    private static MongoTemplate template;
    private static String databaseName;
    private static MongoReadyNotificationStore notifications;
    private static MongoDeliveryStatusStore deliveries;
    private static MongoWhatsAppOptOutStore optOuts;

    private final Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);

    @BeforeAll
    static void connect() {
        String uri = System.getProperty(URI_PROPERTY);
        if (uri == null || uri.isBlank()) {
            throw new IllegalStateException("Propriedade " + URI_PROPERTY + " ausente: este teste só roda no CI, "
                    + "contra o MongoDB descartável (veja backend-tests.yml)");
        }
        requireLoopbackOnly(uri);
        databaseName = DATABASE_PREFIX + UUID.randomUUID().toString().replace("-", "");
        client = MongoClients.create(uri);
        template = new MongoTemplate(new SimpleMongoClientDatabaseFactory(client, databaseName));
        notifications = new MongoReadyNotificationStore(template);
        deliveries = new MongoDeliveryStatusStore(template);
        optOuts = new MongoWhatsAppOptOutStore(template);
    }

    @AfterAll
    static void dropOnlyTheDisposableDatabase() {
        if (client != null && databaseName != null && databaseName.startsWith(DATABASE_PREFIX)) {
            client.getDatabase(databaseName).drop();
        }
        if (client != null) {
            client.close();
        }
    }

    @BeforeEach
    void clean() {
        template.remove(new Query(), ReadyNotification.class);
        template.getCollection("orders").deleteMany(new Document());
        template.getCollection("whatsapp_opt_outs").deleteMany(new Document());
    }

    private static void requireLoopbackOnly(String connectionUri) {
        if (!connectionUri.startsWith("mongodb://")) {
            throw new IllegalStateException("Recusado: só mongodb:// local é aceito (nada de mongodb+srv/Atlas)");
        }
        for (String hostAndPort : new ConnectionString(connectionUri).getHosts()) {
            int colon = hostAndPort.lastIndexOf(':');
            String host = colon > 0 && !hostAndPort.endsWith("]") ? hostAndPort.substring(0, colon) : hostAndPort;
            if (!LOOPBACK.contains(host)) {
                throw new IllegalStateException("Recusado: host não é loopback: " + host);
            }
        }
    }

    // ---------- apoio ----------

    private static String newCode() {
        return "PM-IT-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    /** Uma tentativa já aceita pela Meta, como o use case a deixa: reservada e finalizada com o id da mensagem. */
    private void acceptedAttempt(String code, String messageId, boolean confirmedResend) {
        String claim = UUID.randomUUID().toString();
        assertThat(notifications.claim(code, claim, now, LEASE, confirmedResend, confirmedResend ? "ana" : null)).isTrue();
        assertThat(notifications.finish(code, claim, ReadyNotificationState.ACCEPTED, messageId, null, now)).isTrue();
    }

    private Document raw(String code) {
        return template.getCollection(ReadyNotification.COLLECTION).find(new Document("_id", code)).first();
    }

    private Result apply(String code, String messageId, WhatsAppDeliveryStatus status) {
        return deliveries.apply(code, messageId, status, now, null, now, WINDOW);
    }

    private static <T> List<T> race(int threads, IntFunction<T> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<T>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            int index = i;
            futures.add(pool.submit(() -> {
                start.await();
                return task.apply(index);
            }));
        }
        start.countDown();
        List<T> results = new ArrayList<>();
        for (Future<T> future : futures) {
            results.add(future.get(30, TimeUnit.SECONDS));
        }
        pool.shutdownNow();
        return results;
    }

    private static byte[] payload(String statusesJson, String messagesJson) {
        String value = "{" + (statusesJson == null ? "" : "\"statuses\":[" + statusesJson + "]") + (statusesJson != null && messagesJson != null ? "," : "")
                + (messagesJson == null ? "" : "\"messages\":[" + messagesJson + "]") + "}";
        return ("{\"object\":\"whatsapp_business_account\",\"entry\":[{\"changes\":[{\"field\":\"messages\",\"value\":" + value + "}]}]}")
                .getBytes(StandardCharsets.UTF_8);
    }

    private static String statusJson(String id, String status, String code) {
        return "{\"id\":\"" + id + "\",\"status\":\"" + status + "\",\"timestamp\":\"1762690000\",\"biz_opaque_callback_data\":\"" + code + "\"}";
    }

    private WhatsAppWebhookService service() {
        return new WhatsAppWebhookService(deliveries, optOuts, Clock.systemUTC());
    }

    // ---------- gravação e leitura reais ----------

    @Test
    void theStatusIsStoredWithTheRealTypesAndReadBackThroughTheRealMapping() {
        String code = newCode();
        acceptedAttempt(code, "wamid.A1", false);

        assertThat(deliveries.apply(code, "wamid.A1", WhatsAppDeliveryStatus.FAILED, now.minusSeconds(2), "131026", now, WINDOW)).isEqualTo(Result.APPLIED);

        Document raw = raw(code);
        assertThat(raw.get("deliveryStatus")).isEqualTo("FAILED");
        assertThat(((Number) raw.get("deliveryRank")).intValue()).isEqualTo(2);
        assertThat(raw.get("deliveryEventAt")).isEqualTo(Date.from(now.minusSeconds(2)));
        assertThat(raw.get("deliveryUpdatedAt")).isEqualTo(Date.from(now));
        assertThat(raw.get("deliveryErrorCode")).isEqualTo("131026");
        assertThat(raw.get("state")).as("o estado do envio não é alterado pelo webhook").isEqualTo("ACCEPTED");
        assertThat(raw.get("providerMessageId")).isEqualTo("wamid.A1");

        ReadyNotification read = notifications.find(code).orElseThrow();
        assertThat(read.getDeliveryStatus()).isEqualTo(WhatsAppDeliveryStatus.FAILED);
        assertThat(read.getDeliveryRank()).isEqualTo(2);
        assertThat(read.getDeliveryErrorCode()).isEqualTo("131026");
        assertThat(read.getState()).isEqualTo(ReadyNotificationState.ACCEPTED);
    }

    @Test
    void theStatusAdvancesOnlyForwardAndNeverGoesBack() {
        String code = newCode();
        acceptedAttempt(code, "wamid.A1", false);

        assertThat(apply(code, "wamid.A1", WhatsAppDeliveryStatus.SENT)).isEqualTo(Result.APPLIED);
        assertThat(apply(code, "wamid.A1", WhatsAppDeliveryStatus.SENT)).as("repetido").isEqualTo(Result.DUPLICATE_OR_STALE);
        assertThat(apply(code, "wamid.A1", WhatsAppDeliveryStatus.READ)).as("lido antes de entregue").isEqualTo(Result.APPLIED);
        assertThat(apply(code, "wamid.A1", WhatsAppDeliveryStatus.DELIVERED)).as("entregue tardio").isEqualTo(Result.DUPLICATE_OR_STALE);
        assertThat(apply(code, "wamid.A1", WhatsAppDeliveryStatus.SENT)).as("enviado tardio").isEqualTo(Result.DUPLICATE_OR_STALE);
        assertThat(apply(code, "wamid.A1", WhatsAppDeliveryStatus.FAILED)).as("falha tardia").isEqualTo(Result.DUPLICATE_OR_STALE);

        assertThat(raw(code).get("deliveryStatus")).isEqualTo("READ");
    }

    @Test
    void aDeliveryReceiptBeatsAnEarlierFailureAndTheErrorCodeIsCleared() {
        String code = newCode();
        acceptedAttempt(code, "wamid.A1", false);
        deliveries.apply(code, "wamid.A1", WhatsAppDeliveryStatus.FAILED, now, "131026", now, WINDOW);

        assertThat(apply(code, "wamid.A1", WhatsAppDeliveryStatus.DELIVERED)).isEqualTo(Result.APPLIED);

        Document raw = raw(code);
        assertThat(raw.get("deliveryStatus")).isEqualTo("DELIVERED");
        assertThat(raw.containsKey("deliveryErrorCode")).isFalse();
    }

    // ---------- correlação ----------

    @Test
    void aMessageIdThatIsNotTheCurrentAttemptsNeverUpdatesIt() {
        String code = newCode();
        String other = newCode();
        acceptedAttempt(code, "wamid.A1", false);
        acceptedAttempt(other, "wamid.B1", false);

        assertThat(apply(code, "wamid.B1", WhatsAppDeliveryStatus.READ)).as("id do outro pedido").isEqualTo(Result.UNKNOWN_MESSAGE);
        assertThat(apply(code, "wamid.DESCONHECIDO", WhatsAppDeliveryStatus.READ)).isEqualTo(Result.UNKNOWN_MESSAGE);
        assertThat(apply("PM-IT-NAOEXISTE", "wamid.A1", WhatsAppDeliveryStatus.READ)).isEqualTo(Result.UNKNOWN_MESSAGE);

        assertThat(raw(code).containsKey("deliveryStatus")).isFalse();
        assertThat(raw(other).containsKey("deliveryStatus")).isFalse();
    }

    @Test
    void afterAConfirmedResendTheOldAttemptsEventsAreIgnoredAndTheNewOnesApply() {
        String code = newCode();
        acceptedAttempt(code, "wamid.A1", false);
        apply(code, "wamid.A1", WhatsAppDeliveryStatus.DELIVERED);

        acceptedAttempt(code, "wamid.A2", true);

        Document afterClaim = raw(code);
        assertThat(afterClaim.containsKey("deliveryStatus")).as("a nova tentativa começa sem status herdado").isFalse();
        assertThat(afterClaim.containsKey("deliveryRank")).isFalse();
        assertThat(apply(code, "wamid.A1", WhatsAppDeliveryStatus.READ)).as("evento tardio da tentativa anterior").isEqualTo(Result.UNKNOWN_MESSAGE);
        assertThat(raw(code).containsKey("deliveryStatus")).isFalse();
        assertThat(apply(code, "wamid.A2", WhatsAppDeliveryStatus.SENT)).isEqualTo(Result.APPLIED);
        assertThat(raw(code).get("deliveryStatus")).isEqualTo("SENT");
    }

    @Test
    void anAttemptStillBeingRecordedIsPendingThenAppliesOnceTheIdIsStored() {
        String code = newCode();
        String claim = UUID.randomUUID().toString();
        notifications.claim(code, claim, now, LEASE, false, null);

        assertThat(apply(code, "wamid.A1", WhatsAppDeliveryStatus.SENT)).isEqualTo(Result.PENDING_ATTEMPT);
        assertThat(deliveries.apply(code, "wamid.A1", WhatsAppDeliveryStatus.SENT, now, null, now.plus(Duration.ofMinutes(10)), WINDOW))
                .as("reserva abandonada: não há o que esperar").isEqualTo(Result.UNKNOWN_MESSAGE);

        notifications.finish(code, claim, ReadyNotificationState.ACCEPTED, "wamid.A1", null, now);
        assertThat(apply(code, "wamid.A1", WhatsAppDeliveryStatus.SENT)).isEqualTo(Result.APPLIED);
    }

    // ---------- concorrência ----------

    @Test
    void twelveConcurrentEventsInShuffledOrderConvergeToTheMostAdvancedStatus() throws Exception {
        String code = newCode();
        acceptedAttempt(code, "wamid.A1", false);
        List<WhatsAppDeliveryStatus> events = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            events.add(WhatsAppDeliveryStatus.SENT);
            events.add(WhatsAppDeliveryStatus.DELIVERED);
            events.add(WhatsAppDeliveryStatus.READ);
            events.add(WhatsAppDeliveryStatus.FAILED);
        }
        Collections.shuffle(events, new Random(42));

        List<Result> results = race(CONCURRENT_REQUESTS, i -> apply(code, "wamid.A1", events.get(i)));

        assertThat(results).doesNotContain(Result.UNKNOWN_MESSAGE, Result.PENDING_ATTEMPT);
        assertThat(raw(code).get("deliveryStatus")).isEqualTo("READ");
        assertThat(((Number) raw(code).get("deliveryRank")).intValue()).isEqualTo(4);
    }

    // ---------- fluxo completo do serviço ----------

    @Test
    void aDeliveryWebhookNeverChangesTheOrderDocument() {
        String code = newCode();
        acceptedAttempt(code, "wamid.A1", false);
        template.getCollection("orders").insertOne(new Document("order_code", code).append("status", "READY")
                .append("phone_number", "21999998888").append("orderType", "TAKEAWAY"));
        Document before = template.getCollection("orders").find(new Document("order_code", code)).first();

        WhatsAppWebhookService service = service();
        for (String status : new String[]{"sent", "delivered", "read", "failed"}) {
            assertThat(service.process(payload(statusJson("wamid.A1", status, code), null))).isEqualTo(WhatsAppWebhookService.Outcome.OK);
        }

        assertThat(template.getCollection("orders").find(new Document("order_code", code)).first())
                .as("o pedido (inclusive o status READY) permanece exatamente igual").isEqualTo(before);
        assertThat(raw(code).get("deliveryStatus")).isEqualTo("READ");
    }

    @Test
    void aCustomersStopReplyRecordsTheOptOutOnceWithoutKeepingAnyConversation() {
        WhatsAppWebhookService service = service();
        byte[] reply = payload(null, "{\"from\":\"5521999998888\",\"id\":\"wamid.IN1\",\"type\":\"text\",\"text\":{\"body\":\"PARAR\"}}");

        assertThat(service.process(reply)).isEqualTo(WhatsAppWebhookService.Outcome.OK);
        assertThat(service.process(reply)).as("reentrega do mesmo evento").isEqualTo(WhatsAppWebhookService.Outcome.OK);

        assertThat(optOuts.isOptedOut("2199998888")).isTrue();
        assertThat(template.getCollection("whatsapp_opt_outs").countDocuments()).isEqualTo(1L);
        Document doc = template.getCollection("whatsapp_opt_outs").find(new Document("_id", "2199998888")).first();
        assertThat(doc.get("source")).isEqualTo("CUSTOMER_REPLY");
        assertThat(doc.keySet()).containsExactlyInAnyOrder("_id", "revokedAt", "source");
        assertThat(doc.toString()).doesNotContain("PARAR");
    }

    @Test
    void aMixedBatchAppliesEverythingAndAcknowledgesEverything() {
        String a = newCode();
        String b = newCode();
        acceptedAttempt(a, "wamid.A1", false);
        acceptedAttempt(b, "wamid.B1", false);
        byte[] batch = payload(statusJson("wamid.A1", "delivered", a) + "," + statusJson("wamid.B1", "read", b) + "," + statusJson("wamid.X", "read", a),
                "{\"from\":\"5521988887777\",\"type\":\"text\",\"text\":{\"body\":\"sair\"}}");

        assertThat(service().process(batch)).isEqualTo(WhatsAppWebhookService.Outcome.OK);

        assertThat(raw(a).get("deliveryStatus")).isEqualTo("DELIVERED");
        assertThat(raw(b).get("deliveryStatus")).isEqualTo("READ");
        // chave = DDD + 8 últimos dígitos de 5521988887777 (ver WhatsAppPhoneKey)
        assertThat(optOuts.isOptedOut("2188887777")).isTrue();
        assertThat(template.getCollection("whatsapp_opt_outs").countDocuments(new Document("_id", "2188887777"))).isEqualTo(1L);
    }
}
