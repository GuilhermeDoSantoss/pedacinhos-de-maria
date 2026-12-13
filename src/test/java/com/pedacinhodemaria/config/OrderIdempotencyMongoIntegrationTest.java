package com.pedacinhodemaria.config;

import com.mongodb.ConnectionString;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.SimpleMongoClientDatabaseFactory;

import java.time.Instant;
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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Idempotência da criação de pedidos contra um MongoDB REAL e descartável: o índice único e esparso que o
 * MongoIndexInitializer cria em orders.idempotency_key. É ele que impede dois pedidos para a mesma tentativa
 * quando duas requisições chegam ao mesmo tempo.
 *
 * Só roda no CI (tag mongo-integration, excluída por padrão pelo pom): só mongodb:// em loopback, banco de nome
 * único (ord_idem_it_*) removido ao final, sem contexto Spring e sem application.yml.
 */
@Tag("mongo-integration")
class OrderIdempotencyMongoIntegrationTest {

    private static final String URI_PROPERTY = "spring.data.mongodb.uri";
    private static final String DATABASE_PREFIX = "ord_idem_it_";
    private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "::1", "[::1]");
    private static final int CONCURRENT_REQUESTS = 12;

    private static MongoClient client;
    private static MongoTemplate template;
    private static String databaseName;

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
    void recreateTheIndex() {
        template.dropCollection("orders");
        new MongoIndexInitializer(template).ensureOrderIdempotencyKeyUniqueIndex();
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

    private static Order order(String code, String idempotencyKey) {
        return Order.builder().orderCode(code).customerName("Cliente Fictício").status(OrderStatus.RECEIVED)
                .idempotencyKey(idempotencyKey).idempotencyFingerprint(idempotencyKey == null ? null : "f".repeat(64))
                .createdAt(Instant.now()).updatedAt(Instant.now()).build();
    }

    @Test
    void theIndexIsUniqueAndSparseAndCreatingItTwiceChangesNothing() {
        new MongoIndexInitializer(template).ensureOrderIdempotencyKeyUniqueIndex();

        Document index = null;
        for (Document candidate : template.getCollection("orders").listIndexes()) {
            if (MongoIndexInitializer.ORDER_IDEMPOTENCY_INDEX.equals(candidate.getString("name"))) {
                index = candidate;
            }
        }
        assertThat(index).isNotNull();
        assertThat(index.get("key", Document.class)).isEqualTo(new Document("idempotency_key", 1));
        assertThat(index.getBoolean("unique")).isTrue();
        assertThat(index.getBoolean("sparse")).isTrue();
    }

    @Test
    void ordersWithoutAKeyNeverConflictWithEachOtherAndTheFieldIsNotStored() {
        template.insert(order("PM-SEM-CHAVE-1", null));
        template.insert(order("PM-SEM-CHAVE-2", null));
        template.insert(order("PM-SEM-CHAVE-3", null));

        assertThat(template.getCollection("orders").countDocuments()).isEqualTo(3L);
        assertThat(template.getCollection("orders").countDocuments(new Document("idempotency_key", new Document("$exists", true))))
                .isZero();
    }

    @Test
    void theSameKeyNeverIdentifiesTwoOrders() {
        template.insert(order("PM-IDEM-A", "tentativa-0123456789-abc"));

        assertThatThrownBy(() -> template.insert(order("PM-IDEM-B", "tentativa-0123456789-abc")))
                .isInstanceOf(DuplicateKeyException.class);

        template.insert(order("PM-IDEM-C", "tentativa-0123456789-xyz"));
        assertThat(template.getCollection("orders").countDocuments()).isEqualTo(2L);
    }

    @Test
    void simultaneousAttemptsWithTheSameKeyCreateExactlyOneOrder() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(CONCURRENT_REQUESTS);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        try {
            for (int i = 0; i < CONCURRENT_REQUESTS; i++) {
                String code = "PM-RACE-" + i;
                results.add(pool.submit(() -> {
                    start.await();
                    try {
                        template.insert(order(code, "tentativa-simultanea-0001"));
                        return true;
                    } catch (DuplicateKeyException ex) {
                        return false;
                    }
                }));
            }
            start.countDown();
            int created = 0;
            for (Future<Boolean> result : results) {
                if (result.get(30, TimeUnit.SECONDS)) {
                    created++;
                }
            }
            assertThat(created).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(template.getCollection("orders").countDocuments(new Document("idempotency_key", "tentativa-simultanea-0001")))
                .isEqualTo(1L);
    }
}
