package com.pedacinhodemaria.config;

import com.mongodb.ConnectionString;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.domain.OrderType;
import com.pedacinhodemaria.modules.order.domain.ReadyNotification;
import com.pedacinhodemaria.modules.order.domain.ReadyNotificationState;
import com.pedacinhodemaria.modules.order.domain.WhatsAppDeliveryStatus;
import com.pedacinhodemaria.modules.order.domain.WhatsAppOptOutSource;
import com.pedacinhodemaria.modules.order.service.DeliveryStatusStore;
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
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Retenção de ready_notifications contra um MongoDB REAL e descartável: o índice de expiração que o
 * MongoIndexInitializer cria, o ajuste no lugar, o desligamento, a exclusão feita pelo próprio banco e a
 * convivência com a reserva atômica, o webhook tardio e a revogação.
 *
 * Só roda no CI (tag mongo-integration, excluída por padrão pelo pom), com as mesmas proteções de
 * ReadyNotificationMongoIntegrationTest: só mongodb:// com todos os hosts em loopback, banco de nome único
 * (rn_ret_it_*) removido ao final, sem contexto Spring, sem application.yml e sem envio real.
 */
@Tag("mongo-integration")
class ReadyNotificationRetentionMongoIntegrationTest {

    private static final String URI_PROPERTY = "spring.data.mongodb.uri";
    private static final String DATABASE_PREFIX = "rn_ret_it_";
    private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "::1", "[::1]");
    private static final String COLLECTION = ReadyNotification.COLLECTION;
    private static final String TTL_INDEX = MongoIndexInitializer.READY_NOTIFICATIONS_TTL_INDEX;
    private static final Duration LEASE = Duration.ofMinutes(2);
    private static final int ORDER_DAYS = 30;
    private static final int CONCURRENT_REQUESTS = 12;

    private static MongoClient client;
    private static MongoTemplate template;
    private static String databaseName;
    private static MongoReadyNotificationStore store;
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
        store = new MongoReadyNotificationStore(template);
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
        template.dropCollection(COLLECTION);
        template.dropCollection("orders");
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

    // ---------- o índice ----------

    @Test
    void byDefaultNoExpirationIndexIsCreatedAndOldRecordsStay() {
        accepted("PM-RET-OLD1", now.minus(400, ChronoUnit.DAYS));

        retention(false, 1).ensureReadyNotificationRetention(ORDER_DAYS);

        assertThat(ttlIndex()).isNull();
        assertThat(store.find("PM-RET-OLD1")).isPresent();
    }

    @Test
    void whenEnabledTheIndexExpiresRecordsOnlyAfterTheOrderRetentionPlusTheMargin() {
        retention(true, 1).ensureReadyNotificationRetention(ORDER_DAYS);

        Document index = ttlIndex();
        assertThat(index).isNotNull();
        assertThat(index.get("key", Document.class)).isEqualTo(new Document("claimedAt", 1));
        assertThat(((Number) index.get("expireAfterSeconds")).longValue()).isEqualTo(Duration.ofDays(31).toSeconds());
        assertThat(index.containsKey("unique")).isFalse();
    }

    @Test
    void theExpirationIsAdjustedInPlaceAndRunningTwiceChangesNothing() {
        retention(true, 1).ensureReadyNotificationRetention(ORDER_DAYS);
        retention(true, 1).ensureReadyNotificationRetention(ORDER_DAYS);
        assertThat(((Number) ttlIndex().get("expireAfterSeconds")).longValue()).isEqualTo(Duration.ofDays(31).toSeconds());

        retention(true, 2).ensureReadyNotificationRetention(90);

        assertThat(((Number) ttlIndex().get("expireAfterSeconds")).longValue()).isEqualTo(Duration.ofDays(92).toSeconds());
        assertThat(indexNames()).containsExactlyInAnyOrder("_id_", TTL_INDEX);
    }

    @Test
    void turningTheRetentionOffRemovesOnlyTheExpirationAndKeepsEveryRecord() {
        retention(true, 1).ensureReadyNotificationRetention(ORDER_DAYS);
        accepted("PM-RET-KEEP", now.minus(400, ChronoUnit.DAYS));

        retention(false, 1).ensureReadyNotificationRetention(ORDER_DAYS);

        assertThat(ttlIndex()).isNull();
        assertThat(indexNames()).containsExactly("_id_");
        assertThat(store.find("PM-RET-KEEP")).isPresent();
    }

    @Test
    void theOptOutCollectionNeverGetsAnExpiration() {
        optOuts.optOut("2199998888", now.minus(400, ChronoUnit.DAYS), WhatsAppOptOutSource.STAFF, "ana", "PM-RET-OPT1");

        retention(true, 1).ensureReadyNotificationRetention(ORDER_DAYS);

        List<Document> indexes = template.getCollection("whatsapp_opt_outs").listIndexes().into(new ArrayList<>());
        assertThat(indexes).noneMatch(index -> index.containsKey("expireAfterSeconds"));
        assertThat(optOuts.isOptedOut("2199998888")).isTrue();
    }

    // ---------- a idempotência continua igual com o índice presente ----------

    @Test
    void withTheExpirationIndexOnlyOneOfManySimultaneousClaimsWins() throws Exception {
        retention(true, 1).ensureReadyNotificationRetention(ORDER_DAYS);

        ExecutorService pool = Executors.newFixedThreadPool(CONCURRENT_REQUESTS);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 0; i < CONCURRENT_REQUESTS; i++) {
                String claimId = "claim-" + i;
                results.add(pool.submit(() -> {
                    start.await();
                    return store.claim("PM-RET-RACE", claimId, now, LEASE, false, null);
                }));
            }
            start.countDown();
            int winners = 0;
            for (Future<Boolean> result : results) {
                if (result.get(30, TimeUnit.SECONDS)) {
                    winners++;
                }
            }
            assertThat(winners).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(template.getCollection(COLLECTION).countDocuments()).isEqualTo(1);
    }

    @Test
    void withTheExpirationIndexARetainedRecordStillBlocksASecondSendWithoutConfirmation() {
        retention(true, 1).ensureReadyNotificationRetention(ORDER_DAYS);
        accepted("PM-RET-ACC1", now.minus(29, ChronoUnit.DAYS));
        unknown("PM-RET-UNK1", now.minus(29, ChronoUnit.DAYS));

        assertThat(store.claim("PM-RET-ACC1", "again", now, LEASE, false, null)).isFalse();
        assertThat(store.claim("PM-RET-UNK1", "again", now, LEASE, false, null)).isFalse();
        assertThat(store.find("PM-RET-ACC1").orElseThrow().getState()).isEqualTo(ReadyNotificationState.ACCEPTED);
        assertThat(store.find("PM-RET-UNK1").orElseThrow().getState()).isEqualTo(ReadyNotificationState.UNKNOWN);
    }

    @Test
    void aConfirmedResendRenewsTheDateTheExpirationCountsFrom() {
        Instant first = now.minus(20, ChronoUnit.DAYS);
        accepted("PM-RET-RENEW", first);

        assertThat(store.claim("PM-RET-RENEW", "second", now, LEASE, true, "ana")).isTrue();

        assertThat(store.find("PM-RET-RENEW").orElseThrow().getClaimedAt()).isEqualTo(now);
    }

    @Test
    void withTheExpirationIndexOnlyOneOfManySimultaneousConfirmedResendsWins() throws Exception {
        retention(true, 1).ensureReadyNotificationRetention(ORDER_DAYS);
        accepted("PM-RET-RESEND", now.minus(10, ChronoUnit.DAYS));

        ExecutorService pool = Executors.newFixedThreadPool(CONCURRENT_REQUESTS);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 0; i < CONCURRENT_REQUESTS; i++) {
                String claimId = "resend-" + i;
                results.add(pool.submit(() -> {
                    start.await();
                    return store.claim("PM-RET-RESEND", claimId, now, LEASE, true, "ana");
                }));
            }
            start.countDown();
            int winners = 0;
            for (Future<Boolean> result : results) {
                if (result.get(30, TimeUnit.SECONDS)) {
                    winners++;
                }
            }
            assertThat(winners).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
        ReadyNotification record = store.find("PM-RET-RESEND").orElseThrow();
        assertThat(record.getState()).isEqualTo(ReadyNotificationState.SENDING);
        assertThat(record.getAttempts()).isEqualTo(2);
        assertThat(record.getClaimedAt()).isEqualTo(now);
    }

    /**
     * Pedido antigo cujo registro já expirou: o envio só segue com confirmação, e a confirmação entra pela mesma
     * reserva atômica. Várias confirmações ao mesmo tempo, sem registro nenhum, ainda rendem uma única reserva,
     * que guarda quem confirmou.
     */
    @Test
    void withNoRecordLeftOnlyOneOfManySimultaneousConfirmationsGetsTheClaim() throws Exception {
        retention(true, 1).ensureReadyNotificationRetention(ORDER_DAYS);

        ExecutorService pool = Executors.newFixedThreadPool(CONCURRENT_REQUESTS);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 0; i < CONCURRENT_REQUESTS; i++) {
                String claimId = "confirm-" + i;
                results.add(pool.submit(() -> {
                    start.await();
                    return store.claim("PM-RET-GONE", claimId, now, LEASE, true, "ana");
                }));
            }
            start.countDown();
            int winners = 0;
            for (Future<Boolean> result : results) {
                if (result.get(30, TimeUnit.SECONDS)) {
                    winners++;
                }
            }
            assertThat(winners).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(template.getCollection(COLLECTION).countDocuments()).isEqualTo(1);
        ReadyNotification record = store.find("PM-RET-GONE").orElseThrow();
        assertThat(record.getState()).isEqualTo(ReadyNotificationState.SENDING);
        assertThat(record.getAttempts()).isEqualTo(1);
        assertThat(record.getResendConfirmedBy()).isEqualTo("ana");
        assertThat(record.getResendConfirmedAt()).isEqualTo(now);
    }

    /**
     * O MongoDB só expira campos do tipo data. As duas datas que governam a retenção precisam ser gravadas pelo
     * código real como data BSON: createdAt do pedido e claimedAt do registro.
     */
    @Test
    void theTwoDatesThatGovernTheRetentionAreStoredAsBsonDates() {
        template.save(Order.builder().orderCode("PM-RET-DATES").status(OrderStatus.READY).orderType(OrderType.TAKEAWAY)
                .customerName("Maria Teste").phoneNumber("21999998888").createdAt(now).build());
        accepted("PM-RET-DATES", now);

        Document order = template.getCollection("orders").find(new Document("order_code", "PM-RET-DATES")).first();
        Document record = template.getCollection(COLLECTION).find(new Document("_id", "PM-RET-DATES")).first();

        assertThat(order).isNotNull();
        assertThat(order.get("createdAt")).isInstanceOf(java.util.Date.class);
        assertThat(record).isNotNull();
        assertThat(record.get("claimedAt")).isInstanceOf(java.util.Date.class);
    }

    // ---------- depois que o registro sai ----------

    @Test
    void aLateDeliveryEventForARemovedRecordIsIgnoredAndRecreatesNothing() {
        accepted("PM-RET-LATE", now.minus(40, ChronoUnit.DAYS));
        template.getCollection(COLLECTION).deleteOne(new Document("_id", "PM-RET-LATE"));

        DeliveryStatusStore.Result result = deliveries.apply("PM-RET-LATE", "wamid.FICTICIO-PM-RET-LATE",
                WhatsAppDeliveryStatus.DELIVERED, now, null, now, LEASE);

        assertThat(result).isEqualTo(DeliveryStatusStore.Result.UNKNOWN_MESSAGE);
        assertThat(template.getCollection(COLLECTION).countDocuments()).isZero();
    }

    /**
     * A exclusão é feita pelo próprio MongoDB (o monitor de expiração roda a cada 60 s), por isso a espera.
     * Só o registro mais antigo que a retenção do pedido mais a folga pode sair; todos os outros ficam,
     * inclusive um envio em andamento e os registros históricos sem data ou com data em formato que não é data.
     */
    @Test
    void theDatabaseDeletesOnlyRecordsOlderThanTheOrderRetentionPlusTheMargin() throws Exception {
        accepted("PM-RET-EXPIRED", now.minus(40, ChronoUnit.DAYS));
        accepted("PM-RET-RECENT", now.minus(29, ChronoUnit.DAYS));
        unknown("PM-RET-UNKNOWN", now.minus(29, ChronoUnit.DAYS));
        assertThat(store.claim("PM-RET-SENDING", "in-flight", now, LEASE, false, null)).isTrue();
        template.getCollection(COLLECTION).insertOne(new Document("_id", "PM-RET-NODATE").append("state", "ACCEPTED"));
        template.getCollection(COLLECTION).insertOne(new Document("_id", "PM-RET-TEXTDATE").append("state", "ACCEPTED")
                .append("claimedAt", "2020-01-01T00:00:00Z"));

        retention(true, 1).ensureReadyNotificationRetention(ORDER_DAYS);

        long deadline = System.nanoTime() + Duration.ofSeconds(150).toNanos();
        while (store.find("PM-RET-EXPIRED").isPresent() && System.nanoTime() < deadline) {
            Thread.sleep(2_000);
        }
        assertThat(store.find("PM-RET-EXPIRED")).as("o banco deveria ter expirado o registro antigo").isEmpty();
        assertThat(store.find("PM-RET-RECENT")).isPresent();
        assertThat(store.find("PM-RET-UNKNOWN")).isPresent();
        assertThat(store.find("PM-RET-SENDING")).isPresent();
        assertThat(template.getCollection(COLLECTION).countDocuments(new Document("_id", "PM-RET-NODATE"))).isEqualTo(1);
        assertThat(template.getCollection(COLLECTION).countDocuments(new Document("_id", "PM-RET-TEXTDATE"))).isEqualTo(1);
    }

    // ---------- apoio ----------

    private MongoIndexInitializer retention(boolean enabled, int extraDays) {
        MongoIndexInitializer initializer = new MongoIndexInitializer(template);
        ReflectionTestUtils.setField(initializer, "readyNotificationRetentionEnabled", enabled);
        ReflectionTestUtils.setField(initializer, "readyNotificationRetentionExtraDays", extraDays);
        return initializer;
    }

    private void accepted(String code, Instant at) {
        assertThat(store.claim(code, "claim-" + code, at, LEASE, false, null)).isTrue();
        assertThat(store.finish(code, "claim-" + code, ReadyNotificationState.ACCEPTED, "wamid.FICTICIO-" + code, null, at))
                .isTrue();
    }

    private void unknown(String code, Instant at) {
        assertThat(store.claim(code, "claim-" + code, at, LEASE, false, null)).isTrue();
        assertThat(store.finish(code, "claim-" + code, ReadyNotificationState.UNKNOWN, null, "TIMEOUT", at)).isTrue();
    }

    private Document ttlIndex() {
        return template.getCollection(COLLECTION).listIndexes().into(new ArrayList<>()).stream()
                .filter(index -> TTL_INDEX.equals(index.getString("name"))).findFirst().orElse(null);
    }

    private List<String> indexNames() {
        return template.getCollection(COLLECTION).listIndexes().into(new ArrayList<>()).stream()
                .map(index -> index.getString("name")).toList();
    }
}
