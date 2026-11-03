package com.pedacinhodemaria.modules.payment.repository;

import com.mongodb.ConnectionString;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.pedacinhodemaria.config.MongoIndexInitializer;
import com.pedacinhodemaria.modules.payment.domain.InterventionReason;
import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.domain.PaymentStatus;
import com.pedacinhodemaria.modules.payment.domain.ProviderCharge;
import com.pedacinhodemaria.modules.payment.repository.PaymentReservationRepository.ClaimRequest;
import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.SimpleMongoClientDatabaseFactory;
import org.springframework.data.mongodb.core.index.IndexInfo;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Concorrência e atomicidade contra um MongoDB REAL, opt-in e isolado.
 *
 * NÃO roda em `mvn verify` (o nome termina em IT e o surefire só executa *Test). Para executar, suba um
 * MongoDB descartável LOCAL e informe a URI:
 *
 *   mvn -Dtest=PaymentReservationMongoIT -Dp4.mongo.uri=mongodb://127.0.0.1:27018 -Dsurefire.failIfNoSpecifiedTests=false test
 *
 * Proteções: sem -Dp4.mongo.uri os testes são ignorados; qualquer URI que não seja mongodb:// com TODOS os
 * hosts em loopback (localhost, 127.0.0.1, ::1) faz o teste FALHAR antes de abrir conexão. Não usa o
 * contexto Spring nem application.yml, então nunca lê credenciais do Atlas. Cria um banco com nome único
 * (p4_it_*) e, ao final, remove somente esse banco.
 */
class PaymentReservationMongoIT {

    private static final String URI_PROPERTY = "p4.mongo.uri";
    private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "::1", "[::1]");
    private static final Instant T0 = Instant.now().truncatedTo(ChronoUnit.MILLIS);

    private static MongoClient client;
    private static MongoTemplate template;
    private static MongoPaymentReservationRepository repo;
    private static String databaseName;

    @BeforeAll
    static void connect() {
        String uri = System.getProperty(URI_PROPERTY);
        assumeTrue(uri != null && !uri.isBlank(), "Opt-in: informe -D" + URI_PROPERTY + " com um MongoDB local descartável");
        requireLoopbackOnly(uri);

        databaseName = "p4_it_" + UUID.randomUUID().toString().replace("-", "");
        client = MongoClients.create(uri);
        template = new MongoTemplate(new SimpleMongoClientDatabaseFactory(client, databaseName));
        repo = new MongoPaymentReservationRepository(template);

        MongoIndexInitializer indexes = new MongoIndexInitializer(template);
        ReflectionTestUtils.invokeMethod(indexes, "ensurePaymentActiveUniqueIndex");
        ReflectionTestUtils.invokeMethod(indexes, "ensurePaymentIdUniqueIndex");
    }

    @AfterAll
    static void dropOnlyTheDisposableDatabase() {
        if (client != null && databaseName != null && databaseName.startsWith("p4_it_")) {
            client.getDatabase(databaseName).drop();
        }
        if (client != null) {
            client.close();
        }
    }

    @BeforeEach
    void clean() {
        template.remove(new Query(), Payment.class);
    }

    private static void requireLoopbackOnly(String uri) {
        if (!uri.startsWith("mongodb://")) {
            throw new IllegalStateException("Recusado: só mongodb:// local é aceito (nada de mongodb+srv/Atlas)");
        }
        for (String hostAndPort : new ConnectionString(uri).getHosts()) {
            int colon = hostAndPort.lastIndexOf(':');
            String host = colon > 0 && !hostAndPort.endsWith("]") ? hostAndPort.substring(0, colon) : hostAndPort;
            if (!LOOPBACK.contains(host)) {
                throw new IllegalStateException("Recusado: host não é loopback: " + host);
            }
        }
    }

    private Payment reservation(String paymentId, String orderCode) {
        return Payment.reserve(paymentId, orderCode, new BigDecimal("30.90"), "SANDBOX", T0);
    }

    private ClaimRequest claim(String token, Instant now, Instant replayNotBefore) {
        return new ClaimRequest(token, now, now.plus(Duration.ofSeconds(45)), replayNotBefore);
    }

    private ProviderCharge charge(String id) {
        return new ProviderCharge(id, "qr-" + id, "copy-" + id);
    }

    @Test
    void thePartialUniqueIndexAllowsOnlyOneActiveAttemptPerOrderAndTheSecondReserveReturnsTheFirst() {
        PaymentReservationRepository.ReservationResult first = repo.reserve(reservation("p1", "PM-ONL01"));
        PaymentReservationRepository.ReservationResult second = repo.reserve(reservation("p2", "PM-ONL01"));

        assertThat(first.created()).isTrue();
        assertThat(second.created()).isFalse();
        assertThat(second.payment().getPaymentId()).isEqualTo("p1");
        assertThat(template.findAll(Payment.class)).hasSize(1);

        IndexInfo partial = template.indexOps(Payment.class).getIndexInfo().stream()
                .filter(info -> info.getName().equals("order_code_active_unique")).findFirst().orElseThrow();
        assertThat(partial.isUnique()).isTrue();
        assertThat(partial.getPartialFilterExpression()).isNotBlank();
    }

    @Test
    void aDuplicatePaymentIdIsNeverSwallowedAsIfItWereTheActiveAttemptOfTheOrder() {
        repo.reserve(reservation("p1", "PM-ONL01"));

        // mesmo paymentId para OUTRO pedido: a colisão é do paymentId; não pode virar "tentativa ativa do pedido"
        assertThatThrownBy(() -> repo.reserve(reservation("p1", "PM-ONL02"))).isInstanceOf(DuplicateKeyException.class);
        // mesmo paymentId e mesmo pedido: também é colisão do paymentId
        assertThatThrownBy(() -> repo.reserve(reservation("p1", "PM-ONL01"))).isInstanceOf(DuplicateKeyException.class);

        assertThat(template.findAll(Payment.class)).hasSize(1);
        assertThat(repo.findByPaymentId("p1").orElseThrow().getOrderCode()).isEqualTo("PM-ONL01");
    }

    @Test
    void theRecoveryQueriesSelectOnlyWhatTheyShouldThroughTheRealFieldMapping() {
        MongoPaymentRecoveryRepository recovery = new MongoPaymentRecoveryRepository(template);
        Instant recent = T0.minusSeconds(60);
        Instant old = T0.minus(Duration.ofDays(10));
        template.insert(Payment.builder().paymentId("pend-recent").orderCode("PM-R1").status(PaymentStatus.PENDING)
                .providerTransactionId("ORD-1").createdAt(recent).updatedAt(recent).build());
        template.insert(Payment.builder().paymentId("pend-old").orderCode("PM-R2").status(PaymentStatus.PENDING)
                .providerTransactionId("ORD-2").createdAt(old).updatedAt(old).build());
        template.insert(Payment.builder().paymentId("created").orderCode("PM-R3").status(PaymentStatus.CREATED)
                .createdAt(recent).updatedAt(recent).build());
        template.insert(Payment.builder().paymentId("paid-recent").orderCode("PM-R4").status(PaymentStatus.PAID)
                .providerTransactionId("ORD-4").createdAt(recent).updatedAt(recent).build());
        template.insert(Payment.builder().paymentId("paid-review").orderCode("PM-R5").status(PaymentStatus.PAID)
                .providerTransactionId("ORD-5").reviewRequired(true).createdAt(recent).updatedAt(recent).build());
        template.insert(Payment.builder().paymentId("paid-old").orderCode("PM-R6").status(PaymentStatus.PAID)
                .providerTransactionId("ORD-6").createdAt(old).updatedAt(old).build());

        assertThat(recovery.findPendingForRecovery(T0.minus(Duration.ofDays(3)), 10))
                .extracting(Payment::getPaymentId).containsExactly("pend-recent");
        assertThat(recovery.findPaidForOrderHealing(T0.minus(Duration.ofHours(2)), 10))
                .extracting(Payment::getPaymentId).containsExactly("paid-recent");
        assertThat(recovery.findPendingForRecovery(T0.minus(Duration.ofDays(30)), 1)).hasSize(1);
    }

    @Test
    void endedAttemptsDoNotBlockANewReservationForTheSameOrder() {
        repo.reserve(reservation("p1", "PM-ONL01"));
        repo.mutate("p1", payment -> payment.closeAmbiguousReservation("protocolo", T0));

        PaymentReservationRepository.ReservationResult next = repo.reserve(reservation("p2", "PM-ONL01"));

        assertThat(next.created()).isTrue();
        assertThat(template.findAll(Payment.class)).hasSize(2);
    }

    @Test
    void underConcurrencyExactlyOneClaimWins() throws Exception {
        repo.reserve(reservation("p1", "PM-ONL01"));
        int threads = 16;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger winners = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            String token = "t" + i;
            futures.add(pool.submit(() -> {
                start.await();
                if (repo.tryClaim("p1", claim(token, T0, null)).isPresent()) {
                    winners.incrementAndGet();
                }
                return null;
            }));
        }
        start.countDown();
        for (Future<?> future : futures) {
            future.get(20, TimeUnit.SECONDS);
        }
        pool.shutdownNow();

        Payment stored = repo.findByPaymentId("p1").orElseThrow();
        assertThat(winners.get()).isEqualTo(1);
        assertThat(stored.getCreationAttempts()).isEqualTo(1);
        assertThat(stored.getCreationClaimToken()).startsWith("t");
        assertThat(stored.getFirstCreationAttemptAt()).isEqualTo(T0);
    }

    @Test
    void anExpiredLeaseIsNeverReclaimedUnlessReplayIsExplicitlyAllowedAndInsideTheWindow() {
        repo.reserve(reservation("p1", "PM-ONL01"));
        assertThat(repo.tryClaim("p1", claim("A", T0, null))).isPresent();
        Instant afterLease = T0.plusSeconds(50);

        assertThat(repo.tryClaim("p1", claim("B", T0.plusSeconds(10), T0.minusSeconds(60)))).as("lease vivo").isEmpty();
        assertThat(repo.tryClaim("p1", claim("B", afterLease, null))).as("replay desligado").isEmpty();
        assertThat(repo.tryClaim("p1", claim("B", afterLease, T0.plusSeconds(1)))).as("fora da janela").isEmpty();
        assertThat(repo.tryClaim("p1", claim("B", afterLease, T0.minusSeconds(60)))).as("dentro da janela").isPresent();

        assertThat(repo.findByPaymentId("p1").orElseThrow().getCreationAttempts()).isEqualTo(2);
    }

    @Test
    void completionIsFencedByTheClaimTokenSoAStaleExecutionNeverOverwritesAValidOne() {
        repo.reserve(reservation("p1", "PM-ONL01"));
        repo.tryClaim("p1", claim("A", T0, null));
        Instant afterLease = T0.plusSeconds(50);
        repo.tryClaim("p1", claim("B", afterLease, T0.minusSeconds(60)));

        Optional<Payment> stale = repo.complete("p1", "A", charge("Y"), afterLease, afterLease.plusSeconds(300), afterLease);
        Optional<Payment> valid = repo.complete("p1", "B", charge("X"), afterLease, afterLease.plusSeconds(300), afterLease);
        Optional<Payment> again = repo.complete("p1", "B", charge("Z"), afterLease, afterLease.plusSeconds(300), afterLease);

        assertThat(stale).isEmpty();
        assertThat(valid).isPresent();
        assertThat(again).isEmpty();
        Payment stored = repo.findByPaymentId("p1").orElseThrow();
        assertThat(stored.getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(stored.getProviderTransactionId()).isEqualTo("X");
        assertThat(stored.getQrCode()).isEqualTo("qr-X");
        assertThat(stored.getReadyAt()).isEqualTo(afterLease);
        assertThat(stored.getCreationClaimToken()).isNull();
        assertThat(stored.getCreatedAt()).isEqualTo(T0);
    }

    @Test
    void aClaimHolderWhoseLeaseExpiredButWasNeverReclaimedStillCompletes() {
        repo.reserve(reservation("p1", "PM-ONL01"));
        repo.tryClaim("p1", claim("A", T0, null));

        Optional<Payment> late = repo.complete("p1", "A", charge("X"), T0.plusSeconds(100), T0.plusSeconds(400), T0.plusSeconds(100));

        assertThat(late).isPresent();
    }

    @Test
    void releasingOnlyAffectsTheTokenThatHoldsTheClaim() {
        repo.reserve(reservation("p1", "PM-ONL01"));
        repo.tryClaim("p1", claim("A", T0, null));

        repo.releaseClaim("p1", "OUTRO", T0);
        assertThat(repo.findByPaymentId("p1").orElseThrow().getCreationClaimToken()).isEqualTo("A");

        repo.releaseClaim("p1", "A", T0);
        Payment released = repo.findByPaymentId("p1").orElseThrow();
        assertThat(released.getCreationClaimToken()).isNull();
        assertThat(released.getCreationAttempts()).isEqualTo(1);
        assertThat(repo.tryClaim("p1", claim("C", T0.plusSeconds(1), null))).as("primeira tentativa já gasta").isEmpty();
    }

    @Test
    void evidenceCompletesOnlyAnUnresolvedReservationAndThenFencesTheInFlightExecution() {
        repo.reserve(reservation("p1", "PM-ONL01"));
        repo.tryClaim("p1", claim("A", T0, null));

        assertThat(repo.completeByEvidence("p1", charge("ADOTADA"), T0.plusSeconds(60))).isPresent();
        assertThat(repo.complete("p1", "A", charge("Y"), T0, T0.plusSeconds(300), T0)).isEmpty();
        assertThat(repo.completeByEvidence("p1", charge("OUTRA"), T0.plusSeconds(61))).isEmpty();

        Payment stored = repo.findByPaymentId("p1").orElseThrow();
        assertThat(stored.getProviderTransactionId()).isEqualTo("ADOTADA");
        assertThat(stored.isPastDeadline(T0.plusSeconds(60))).isTrue();
    }

    @Test
    void adoptionMarksTheExecutionUnaccountedOnlyWhenAClaimWasStillRegistered() {
        repo.reserve(reservation("p1", "PM-ONL01"));
        repo.reserve(reservation("p2", "PM-ONL02"));
        repo.tryClaim("p1", claim("A", T0, null));

        Payment withClaim = repo.completeByEvidence("p1", charge("X"), T0.plusSeconds(60)).orElseThrow();
        Payment withoutClaim = repo.completeByEvidence("p2", charge("Z"), T0.plusSeconds(60)).orElseThrow();

        assertThat(withClaim.isExecutionUnaccounted()).isTrue();
        assertThat(withoutClaim.isExecutionUnaccounted()).isFalse();
        assertThat(repo.findByPaymentId("p1").orElseThrow().isExecutionUnaccounted()).isTrue();
    }

    @Test
    void aReplaceNeverErasesWhatAnotherWriterJustSaved() {
        repo.reserve(reservation("p1", "PM-ONL01"));
        AtomicInteger invocations = new AtomicInteger();

        Payment result = repo.mutate("p1", payment -> {
            if (invocations.incrementAndGet() == 1) {
                // outro escritor altera o documento depois da leitura e antes do replace
                repo.tryClaim("p1", claim("A", T0, null));
            }
            payment.flagIntervention(InterventionReason.ORPHAN_CHARGE_APPROVED, T0);
        });

        assertThat(invocations.get()).isEqualTo(2);
        Payment stored = repo.findByPaymentId("p1").orElseThrow();
        assertThat(stored.getCreationClaimToken()).isEqualTo("A");
        assertThat(stored.getInterventionReason()).isEqualTo(InterventionReason.ORPHAN_CHARGE_APPROVED);
        assertThat(result.getCreationClaimToken()).isEqualTo("A");
    }

    @Test
    void extraChargesRoundTripThroughTheDocumentMapping() {
        repo.reserve(reservation("p1", "PM-ONL01"));
        repo.completeByEvidence("p1", charge("X"), T0);

        repo.mutate("p1", payment -> payment.addOrphanCandidate("Y", T0));

        Payment stored = repo.findByPaymentId("p1").orElseThrow();
        assertThat(stored.getOrphanCharges()).hasSize(1);
        assertThat(stored.getOrphanCharges().get(0).getProviderTransactionId()).isEqualTo("Y");
        assertThat(stored.getOrphanCharges().get(0).getDetectedAt()).isEqualTo(T0);
        assertThat(stored.hasUnresolvedOrphans()).isTrue();
        Document raw = template.getCollection("payments").find(new Document("payment_id", "p1")).first();
        assertThat(raw).isNotNull();
        assertThat(raw.getList("orphan_charges", Document.class).get(0).getString("provider_transaction_id")).isEqualTo("Y");
    }

    @Test
    void aDocumentWrittenBeforeTheReservationFieldsStillWorksAsRevisionZero() {
        template.getCollection("payments").insertOne(new Document()
                .append("payment_id", "legacy")
                .append("order_code", "PM-OLD01")
                .append("paymentMethod", "PIX")
                .append("amount", "30.90")
                .append("status", "PENDING")
                .append("provider", "SANDBOX")
                .append("provider_transaction_id", "ORD-OLD")
                .append("events", new ArrayList<>())
                .append("review_required", false)
                .append("createdAt", Date.from(T0)));

        Payment legacy = repo.findByPaymentId("legacy").orElseThrow();
        assertThat(legacy.getRevision()).isZero();
        assertThat(legacy.getOrphanCharges()).isEmpty();
        assertThat(legacy.getCreationAttempts()).isZero();

        Payment mutated = repo.mutate("legacy", payment -> payment.flagIntervention(InterventionReason.ORPHAN_CHARGE_MISMATCH, T0));

        assertThat(mutated.getRevision()).isEqualTo(1L);
        assertThat(repo.findByPaymentId("legacy").orElseThrow().getInterventionReason())
                .isEqualTo(InterventionReason.ORPHAN_CHARGE_MISMATCH);
    }
}
