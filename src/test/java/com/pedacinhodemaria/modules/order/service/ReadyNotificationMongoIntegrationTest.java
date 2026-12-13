package com.pedacinhodemaria.modules.order.service;

import com.mongodb.ConnectionString;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.domain.OrderType;
import com.pedacinhodemaria.modules.order.domain.ReadyNotification;
import com.pedacinhodemaria.modules.order.domain.ReadyNotificationState;
import com.pedacinhodemaria.modules.order.domain.WhatsAppConsent;
import com.pedacinhodemaria.modules.order.domain.WhatsAppOptOutSource;
import com.pedacinhodemaria.modules.order.repository.OrderRepository;
import com.pedacinhodemaria.shared.exception.ReadyNotificationConfirmationRequiredException;
import com.pedacinhodemaria.shared.exception.ReadyNotificationConflictException;
import com.pedacinhodemaria.shared.exception.ReadyNotificationNotRecordedException;
import com.pedacinhodemaria.shared.exception.WhatsAppConsentRequiredException;
import com.pedacinhodemaria.shared.exception.WhatsAppConsentRevokedException;
import com.pedacinhodemaria.shared.exception.WhatsAppMessageRejectedException;
import com.pedacinhodemaria.shared.exception.WhatsAppResultUnknownException;
import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.SimpleMongoClientDatabaseFactory;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.repository.support.MongoRepositoryFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.IntFunction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Registro de notificação de "pedido pronto" contra um MongoDB REAL e descartável: reserva atômica
 * (upsert condicional), chave duplicada, estados, reenvio confirmado, falha do banco depois de a Meta
 * aceitar e convivência com a regravação do pedido (save()).
 *
 * Só roda no CI (tag mongo-integration, excluída por padrão pelo pom), no job que fornece um MongoDB
 * descartável em 127.0.0.1. A URI vem da propriedade de sistema que o próprio pom define para o Surefire;
 * esta classe não lê application.yml, variáveis de ambiente nem credenciais.
 *
 * Isolamento (mesmas proteções de PaymentReservationMongoIT): só mongodb:// com TODOS os hosts em loopback;
 * qualquer outra URI faz o teste FALHAR antes de abrir conexão. Cria um banco de nome único (rn_it_*) e, ao
 * final, remove somente esse banco. Não usa o contexto Spring. Nenhuma mensagem real é enviada: o provedor
 * do WhatsApp é um dublê.
 */
@Tag("mongo-integration")
class ReadyNotificationMongoIntegrationTest {

    private static final String URI_PROPERTY = "spring.data.mongodb.uri";
    private static final String DATABASE_PREFIX = "rn_it_";
    private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "::1", "[::1]");
    private static final Duration LEASE = SendOrderReadyWhatsAppMessageUseCase.SENDING_LEASE;
    private static final String PHONE = "21999998888";
    private static final int CONCURRENT_REQUESTS = 12;

    private static String uri;
    private static MongoClient client;
    private static MongoTemplate template;
    private static String databaseName;
    private static OrderRepository orders;
    private static MongoReadyNotificationStore store;
    private static MongoWhatsAppOptOutStore optOuts;

    private final MutableClock clock = new MutableClock(Instant.now().truncatedTo(ChronoUnit.MILLIS));
    private final FakeSender sender = new FakeSender();

    @BeforeAll
    static void connect() {
        uri = System.getProperty(URI_PROPERTY);
        if (uri == null || uri.isBlank()) {
            throw new IllegalStateException("Propriedade " + URI_PROPERTY + " ausente: este teste só roda no CI, "
                    + "contra o MongoDB descartável (veja backend-tests.yml)");
        }
        requireLoopbackOnly(uri);

        databaseName = DATABASE_PREFIX + UUID.randomUUID().toString().replace("-", "");
        client = MongoClients.create(uri);
        template = new MongoTemplate(new SimpleMongoClientDatabaseFactory(client, databaseName));
        orders = new MongoRepositoryFactory(template).getRepository(OrderRepository.class);
        store = new MongoReadyNotificationStore(template);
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
        template.remove(new Query(), Order.class);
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

    private boolean claim(String code, String claimId, Instant at, boolean confirmed, String by) {
        return store.claim(code, claimId, at, LEASE, confirmed, by);
    }

    private Document raw(String code) {
        return template.getCollection(ReadyNotification.COLLECTION).find(new Document("_id", code)).first();
    }

    private Document rawOrder(String code) {
        return template.getCollection("orders").find(new Document("order_code", code)).first();
    }

    private static int intOf(Document document, String key) {
        return ((Number) document.get(key)).intValue();
    }

    private void readyOrder(String code) {
        orders.save(Order.builder().orderCode(code).customerName("Maria").status(OrderStatus.READY)
                .phoneNumber(PHONE).orderType(OrderType.TAKEAWAY).createdAt(clock.instant())
                .whatsappConsent(new WhatsAppConsent(clock.instant(), WhatsAppConsent.SOURCE_CUSTOMER_APP, WhatsAppConsent.TEXT_VERSION_V1)).build());
    }

    private SendOrderReadyWhatsAppMessageUseCase useCase(ReadyNotificationStore notificationStore) {
        return new SendOrderReadyWhatsAppMessageUseCase(orders, notificationStore, optOuts, sender, new PhoneNumberNormalizer(), clock);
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

    private static void waitUntil(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
    }

    // ---------- reserva inicial e persistência ----------

    @Test
    void theFirstClaimCreatesTheDocumentKeyedByOrderCodeAndItIsReadBackThroughTheRealMapping() {
        String code = newCode();
        Instant at = clock.instant();

        assertThat(claim(code, "claim-1", at, false, null)).isTrue();

        Document raw = raw(code);
        assertThat(raw).as("documento com _id igual ao orderCode").isNotNull();
        assertThat(raw.get("_id")).isEqualTo(code);
        assertThat(raw.containsKey("orderCode")).as("o orderCode é só o _id, sem campo duplicado").isFalse();
        assertThat(raw.get("state")).isEqualTo("SENDING");
        assertThat(raw.get("claimId")).isEqualTo("claim-1");
        assertThat(raw.get("claimedAt")).isEqualTo(Date.from(at));
        assertThat(intOf(raw, "attempts")).isEqualTo(1);
        for (String absent : new String[]{"finishedAt", "providerMessageId", "failureCode", "resendConfirmedBy", "resendConfirmedAt"}) {
            assertThat(raw.containsKey(absent)).as(absent).isFalse();
        }
        assertThat(template.getCollection(ReadyNotification.COLLECTION).countDocuments(new Document("_id", code))).isEqualTo(1L);

        ReadyNotification stored = store.find(code).orElseThrow();
        assertThat(stored.getOrderCode()).isEqualTo(code);
        assertThat(stored.getState()).isEqualTo(ReadyNotificationState.SENDING);
        assertThat(stored.getClaimId()).isEqualTo("claim-1");
        assertThat(stored.getClaimedAt()).isEqualTo(at);
        assertThat(stored.getAttempts()).isEqualTo(1);
        assertThat(store.find(newCode())).isEmpty();
    }

    // ---------- duplicidade ----------

    @Test
    void aSecondClaimWhileSendingLosesOnDuplicateKeyEvenWithConfirmationAndLeavesTheRecordUntouched() {
        String code = newCode();
        Instant at = clock.instant();
        assertThat(claim(code, "claim-1", at, false, null)).isTrue();

        assertThat(claim(code, "claim-2", at, false, null)).isFalse();
        assertThat(claim(code, "claim-3", at.plusSeconds(5), true, "joao")).isFalse();

        Document raw = raw(code);
        assertThat(raw.get("claimId")).isEqualTo("claim-1");
        assertThat(intOf(raw, "attempts")).isEqualTo(1);
        assertThat(raw.containsKey("resendConfirmedBy")).isFalse();
    }

    @Test
    void twelveSimultaneousClaimsOnANewOrderHaveExactlyOneWinner() throws Exception {
        String code = newCode();
        Instant at = clock.instant();

        List<Boolean> results = race(CONCURRENT_REQUESTS, i -> claim(code, "claim-" + i, at, false, null));

        assertThat(results.stream().filter(Boolean::booleanValue).count()).isEqualTo(1L);
        Document raw = raw(code);
        assertThat(intOf(raw, "attempts")).isEqualTo(1);
        assertThat(raw.get("claimId").toString()).startsWith("claim-");
        assertThat(template.getCollection(ReadyNotification.COLLECTION).countDocuments(new Document("_id", code))).isEqualTo(1L);
    }

    // ---------- estados e reenvio ----------

    @Test
    void finishIsFencedByTheClaimIdAndOnlyAppliesWhileTheRecordIsSending() {
        String code = newCode();
        Instant at = clock.instant();
        claim(code, "claim-1", at, false, null);

        assertThat(store.finish(code, "outra-reserva", ReadyNotificationState.ACCEPTED, "wamid.X", null, at)).isFalse();
        assertThat(raw(code).get("state")).isEqualTo("SENDING");

        assertThat(store.finish(code, "claim-1", ReadyNotificationState.ACCEPTED, "wamid.OK", null, at.plusSeconds(1))).isTrue();
        Document accepted = raw(code);
        assertThat(accepted.get("state")).isEqualTo("ACCEPTED");
        assertThat(accepted.get("providerMessageId")).isEqualTo("wamid.OK");
        assertThat(accepted.get("finishedAt")).isEqualTo(Date.from(at.plusSeconds(1)));
        assertThat(accepted.containsKey("failureCode")).isFalse();

        assertThat(store.finish(code, "claim-1", ReadyNotificationState.REJECTED, null, "131047", at.plusSeconds(2))).isFalse();
        assertThat(raw(code).get("state")).isEqualTo("ACCEPTED");
    }

    @Test
    void rejectedCanBeClaimedAgainWithoutConfirmationAndTheOldFailureIsCleared() {
        String code = newCode();
        Instant at = clock.instant();
        claim(code, "claim-1", at, false, null);
        store.finish(code, "claim-1", ReadyNotificationState.REJECTED, null, "131047", at);
        assertThat(raw(code).get("failureCode")).isEqualTo("131047");

        assertThat(claim(code, "claim-2", at.plusSeconds(1), false, null)).isTrue();

        Document raw = raw(code);
        assertThat(raw.get("state")).isEqualTo("SENDING");
        assertThat(raw.get("claimId")).isEqualTo("claim-2");
        assertThat(intOf(raw, "attempts")).isEqualTo(2);
        assertThat(raw.containsKey("failureCode")).isFalse();
        assertThat(raw.containsKey("finishedAt")).isFalse();
    }

    @Test
    void anUnconfirmedResultNeedsExplicitConfirmationAndTheConfirmationIsRecorded() {
        String code = newCode();
        Instant at = clock.instant();
        claim(code, "claim-1", at, false, null);
        store.finish(code, "claim-1", ReadyNotificationState.UNKNOWN, null, "TIMEOUT", at);

        assertThat(claim(code, "claim-2", at.plusSeconds(1), false, null)).isFalse();
        assertThat(raw(code).get("state")).isEqualTo("UNKNOWN");

        assertThat(claim(code, "claim-3", at.plusSeconds(2), true, "joao")).isTrue();
        Document raw = raw(code);
        assertThat(raw.get("state")).isEqualTo("SENDING");
        assertThat(raw.get("claimId")).isEqualTo("claim-3");
        assertThat(intOf(raw, "attempts")).isEqualTo(2);
        assertThat(raw.get("resendConfirmedBy")).isEqualTo("joao");
        assertThat(raw.get("resendConfirmedAt")).isEqualTo(Date.from(at.plusSeconds(2)));
        assertThat(raw.containsKey("failureCode")).isFalse();
    }

    @Test
    void anAcceptedMessageNeedsExplicitConfirmationToBeRepeated() {
        String code = newCode();
        Instant at = clock.instant();
        claim(code, "claim-1", at, false, null);
        store.finish(code, "claim-1", ReadyNotificationState.ACCEPTED, "wamid.1", null, at);

        assertThat(claim(code, "claim-2", at.plusSeconds(1), false, null)).isFalse();
        assertThat(claim(code, "claim-3", at.plusSeconds(2), true, "ana")).isTrue();

        Document raw = raw(code);
        assertThat(intOf(raw, "attempts")).isEqualTo(2);
        assertThat(raw.get("resendConfirmedBy")).isEqualTo("ana");
        assertThat(raw.containsKey("providerMessageId")).as("o resultado anterior é limpo").isFalse();
    }

    @Test
    void anAbandonedSendingNeedsConfirmationAndAFreshOneNeverDoes() {
        String code = newCode();
        Instant old = clock.instant().minus(Duration.ofMinutes(5));
        Instant now = clock.instant();
        claim(code, "claim-old", old, false, null);

        assertThat(claim(code, "claim-2", now, false, null)).as("abandonado sem confirmação").isFalse();
        assertThat(claim(code, "claim-3", now, true, "ana")).as("abandonado com confirmação").isTrue();
        assertThat(claim(code, "claim-4", now.plusSeconds(1), true, "joao")).as("agora recente: nem com confirmação").isFalse();
        assertThat(raw(code).get("claimId")).isEqualTo("claim-3");
    }

    @Test
    void twelveSimultaneousConfirmedResendsOnAnAcceptedRecordHaveExactlyOneWinner() throws Exception {
        String code = newCode();
        Instant at = clock.instant();
        claim(code, "claim-1", at, false, null);
        store.finish(code, "claim-1", ReadyNotificationState.ACCEPTED, "wamid.1", null, at);

        List<Boolean> results = race(CONCURRENT_REQUESTS, i -> claim(code, "resend-" + i, at.plusSeconds(1), true, "user-" + i));

        assertThat(results.stream().filter(Boolean::booleanValue).count()).isEqualTo(1L);
        Document raw = raw(code);
        assertThat(intOf(raw, "attempts")).as("nenhuma escrita perdida").isEqualTo(2);
        assertThat(raw.get("claimId").toString()).startsWith("resend-");
    }

    @Test
    void aConfirmedClaimOnAMissingRecordCreatesIt() {
        String code = newCode();

        assertThat(claim(code, "claim-1", clock.instant(), true, "ana")).isTrue();

        assertThat(raw(code).get("state")).isEqualTo("SENDING");
        assertThat(intOf(raw(code), "attempts")).isEqualTo(1);
    }

    // ---------- use case com o MongoDB real ----------

    @Test
    void twelveSimultaneousRequestsForAReadyOrderSendExactlyOneMessage() throws Exception {
        String code = newCode();
        readyOrder(code);
        SendOrderReadyWhatsAppMessageUseCase useCase = useCase(store);
        sender.hold = new CountDownLatch(1);
        ConcurrentLinkedQueue<Throwable> failures = new ConcurrentLinkedQueue<>();
        AtomicInteger successes = new AtomicInteger();

        ExecutorService pool = Executors.newFixedThreadPool(CONCURRENT_REQUESTS);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < CONCURRENT_REQUESTS; i++) {
            futures.add(pool.submit(() -> {
                start.await();
                try {
                    useCase.execute(code, false, "ana");
                    successes.incrementAndGet();
                } catch (Throwable t) {
                    failures.add(t);
                }
                return null;
            }));
        }
        start.countDown();
        // os perdedores terminam enquanto o vencedor ainda "fala com o provedor"
        waitUntil(() -> failures.size() >= CONCURRENT_REQUESTS - 1);
        sender.hold.countDown();
        for (Future<?> future : futures) {
            future.get(30, TimeUnit.SECONDS);
        }
        pool.shutdownNow();

        assertThat(sender.calls.get()).isEqualTo(1);
        assertThat(successes.get()).isEqualTo(1);
        assertThat(failures).hasSize(CONCURRENT_REQUESTS - 1).allSatisfy(failure -> assertThat(failure).isInstanceOfAny(
                ReadyNotificationConflictException.class, ReadyNotificationConfirmationRequiredException.class));
        Document raw = raw(code);
        assertThat(raw.get("state")).isEqualTo("ACCEPTED");
        assertThat(raw.get("providerMessageId")).isEqualTo("wamid.IT");
        assertThat(intOf(raw, "attempts")).isEqualTo(1);
    }

    @Test
    void whenTheDatabaseDropsRightAfterTheProviderAcceptedTheInconsistencyIsReportedAndNothingIsResent() {
        String code = newCode();
        readyOrder(code);
        // conexão própria do use case: é fechada exatamente depois de o provedor aceitar a mensagem
        MongoClient doomedClient = MongoClients.create(uri);
        MongoReadyNotificationStore doomedStore = new MongoReadyNotificationStore(
                new MongoTemplate(new SimpleMongoClientDatabaseFactory(doomedClient, databaseName)));
        sender.id = "wamid.LOST";
        sender.onCall = doomedClient::close;

        assertThatThrownBy(() -> useCase(doomedStore).execute(code, false, "ana"))
                .isInstanceOf(ReadyNotificationNotRecordedException.class);

        assertThat(sender.calls.get()).isEqualTo(1);
        // visto por outra conexão: o registro ficou "em envio", nunca "aceito" e nunca apagado
        assertThat(raw(code).get("state")).isEqualTo("SENDING");

        sender.onCall = null;
        assertThatThrownBy(() -> useCase(store).execute(code, true, "joao"))
                .as("dentro do prazo, nem com confirmação").isInstanceOf(ReadyNotificationConflictException.class);
        clock.advance(LEASE.plusSeconds(1));
        assertThatThrownBy(() -> useCase(store).execute(code, false, "ana"))
                .as("depois do prazo, só com confirmação").isInstanceOf(ReadyNotificationConfirmationRequiredException.class);
        assertThat(sender.calls.get()).as("nenhum reenvio automático").isEqualTo(1);

        useCase(store).execute(code, true, "joao");

        assertThat(sender.calls.get()).isEqualTo(2);
        Document raw = raw(code);
        assertThat(raw.get("state")).isEqualTo("ACCEPTED");
        assertThat(raw.get("resendConfirmedBy")).isEqualTo("joao");
        assertThat(intOf(raw, "attempts")).isEqualTo(2);
    }

    @Test
    void anUnconfirmedProviderResultIsNeverResentWithoutExplicitConfirmation() {
        String code = newCode();
        readyOrder(code);
        sender.failure = new WhatsAppResultUnknownException("TIMEOUT", true);

        assertThatThrownBy(() -> useCase(store).execute(code, false, "ana")).isInstanceOf(WhatsAppResultUnknownException.class);
        Document unknown = raw(code);
        assertThat(unknown.get("state")).isEqualTo("UNKNOWN");
        assertThat(unknown.get("failureCode")).isEqualTo("TIMEOUT");

        sender.failure = null;
        clock.advance(Duration.ofDays(2));
        assertThatThrownBy(() -> useCase(store).execute(code, false, "ana"))
                .isInstanceOf(ReadyNotificationConfirmationRequiredException.class);
        assertThat(sender.calls.get()).isEqualTo(1);

        useCase(store).execute(code, true, "ana");

        assertThat(sender.calls.get()).isEqualTo(2);
        Document raw = raw(code);
        assertThat(raw.get("state")).isEqualTo("ACCEPTED");
        assertThat(raw.get("resendConfirmedBy")).isEqualTo("ana");
        assertThat(raw.containsKey("failureCode")).isFalse();
    }

    @Test
    void aProviderRejectionIsRecordedAndMayBeRetriedWithoutConfirmation() {
        String code = newCode();
        readyOrder(code);
        sender.failure = new WhatsAppMessageRejectedException("131047");

        assertThatThrownBy(() -> useCase(store).execute(code, false, "ana")).isInstanceOf(WhatsAppMessageRejectedException.class);
        Document rejected = raw(code);
        assertThat(rejected.get("state")).isEqualTo("REJECTED");
        assertThat(rejected.get("failureCode")).isEqualTo("131047");

        sender.failure = null;
        useCase(store).execute(code, false, "ana");

        Document accepted = raw(code);
        assertThat(accepted.get("state")).isEqualTo("ACCEPTED");
        assertThat(intOf(accepted, "attempts")).isEqualTo(2);
        assertThat(sender.calls.get()).isEqualTo(2);
    }

    @Test
    void orderSavesRunningConcurrentlyNeverEraseTheNotificationRecordNorAddFieldsToTheOrder() throws Exception {
        String code = newCode();
        readyOrder(code);
        AtomicBoolean stop = new AtomicBoolean();
        AtomicInteger saves = new AtomicInteger();
        AtomicReference<Throwable> saverFailure = new AtomicReference<>();
        // o mesmo padrão do UpdateOrderStatusUseCase: carrega o pedido inteiro e regrava com save()
        Thread saver = new Thread(() -> {
            try {
                while (!stop.get()) {
                    Order order = orders.findByOrderCode(code).orElseThrow();
                    order.setUpdatedAt(Instant.now());
                    orders.save(order);
                    saves.incrementAndGet();
                }
            } catch (Throwable t) {
                saverFailure.set(t);
            }
        });
        saver.start();
        waitUntil(() -> saves.get() >= 3);

        useCase(store).execute(code, false, "ana");

        int afterSend = saves.get();
        waitUntil(() -> saves.get() >= afterSend + 3);
        stop.set(true);
        saver.join(10_000);

        assertThat(saverFailure.get()).isNull();
        assertThat(saves.get()).as("o pedido foi regravado durante e depois do envio").isGreaterThanOrEqualTo(6);
        Document record = raw(code);
        assertThat(record.get("state")).isEqualTo("ACCEPTED");
        assertThat(record.get("providerMessageId")).isEqualTo("wamid.IT");
        Document order = rawOrder(code);
        assertThat(order.get("status")).isEqualTo("READY");
        assertThat(order.get("phone_number")).isEqualTo(PHONE);
        assertThat(order.containsKey("readyNotification")).isFalse();

        // uma transição operacional posterior também não toca o registro
        Order delivered = orders.findByOrderCode(code).orElseThrow();
        delivered.setStatus(OrderStatus.DELIVERED);
        orders.save(delivered);
        assertThat(raw(code).get("state")).isEqualTo("ACCEPTED");
        assertThat(raw(code).get("providerMessageId")).isEqualTo("wamid.IT");
        assertThat(rawOrder(code).get("status")).isEqualTo("DELIVERED");
    }

    // ---------- consentimento e revogação com o MongoDB real ----------

    @Test
    void theConsentIsPersistedWithTheOrderAndReadBackThroughTheRealMapping() {
        String code = newCode();
        readyOrder(code);

        Document raw = rawOrder(code);
        Document consent = (Document) raw.get("whatsappConsent");
        assertThat(consent).as("subdocumento gravado no pedido").isNotNull();
        assertThat(consent.get("source")).isEqualTo("CUSTOMER_APP");
        assertThat(consent.get("textVersion")).isEqualTo("v1");
        assertThat(consent.get("grantedAt")).isInstanceOf(Date.class);

        WhatsAppConsent read = orders.findByOrderCode(code).orElseThrow().getWhatsappConsent();
        assertThat(read).isNotNull();
        assertThat(read.getTextVersion()).isEqualTo("v1");
        assertThat(read.getSource()).isEqualTo(WhatsAppConsent.SOURCE_CUSTOMER_APP);
        assertThat(read.getGrantedAt()).isEqualTo(clock.instant());
    }

    @Test
    void anOrderWithoutTheConsentFieldIsReadAsNotAuthorizedAndNeverNotified() {
        String code = newCode();
        template.getCollection("orders").insertOne(new Document("order_code", code).append("status", "READY")
                .append("phone_number", PHONE).append("orderType", "TAKEAWAY"));

        assertThat(orders.findByOrderCode(code).orElseThrow().getWhatsappConsent()).isNull();
        assertThatThrownBy(() -> useCase(store).execute(code, false, "ana")).isInstanceOf(WhatsAppConsentRequiredException.class);
        assertThat(sender.calls.get()).isZero();
        assertThat(raw(code)).as("nada foi reservado").isNull();
    }

    @Test
    void theRevocationRegistryIsAtomicIdempotentAndKeepsTheFirstEvidence() throws Exception {
        String key = WhatsAppPhoneKey.fromNational(PHONE);
        assertThat(optOuts.isOptedOut(key)).isFalse();

        race(CONCURRENT_REQUESTS, i -> {
            optOuts.optOut(key, clock.instant().plusSeconds(i), i % 2 == 0 ? WhatsAppOptOutSource.STAFF : WhatsAppOptOutSource.CUSTOMER_REPLY,
                    i % 2 == 0 ? "user-" + i : null, null);
            return true;
        });

        assertThat(optOuts.isOptedOut(key)).isTrue();
        assertThat(template.getCollection("whatsapp_opt_outs").countDocuments(new Document("_id", key))).isEqualTo(1L);
        Document first = template.getCollection("whatsapp_opt_outs").find(new Document("_id", key)).first();
        optOuts.optOut(key, clock.instant().plusSeconds(999), WhatsAppOptOutSource.STAFF, "outro", "PM-X");
        Document after = template.getCollection("whatsapp_opt_outs").find(new Document("_id", key)).first();
        assertThat(after).as("uma nova revogação não sobrescreve a evidência original").isEqualTo(first);
        assertThat(first.get("_id")).isEqualTo(key);
        assertThat(first.get("revokedAt")).isInstanceOf(Date.class);
    }

    @Test
    void aRevokedNumberBlocksTheSendEvenWithAConfirmedResendAndNothingIsReserved() {
        String code = newCode();
        readyOrder(code);
        optOuts.optOut(WhatsAppPhoneKey.fromWaId("552199998888"), clock.instant(), WhatsAppOptOutSource.CUSTOMER_REPLY, null, null);

        assertThatThrownBy(() -> useCase(store).execute(code, false, "ana")).isInstanceOf(WhatsAppConsentRevokedException.class);
        assertThatThrownBy(() -> useCase(store).execute(code, true, "ana")).isInstanceOf(WhatsAppConsentRevokedException.class);

        assertThat(sender.calls.get()).isZero();
        assertThat(raw(code)).isNull();
    }

    // ---------- dublês ----------

    private static final class MutableClock extends Clock {
        private volatile Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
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
        public Instant instant() {
            return now;
        }
    }

    /** Provedor de WhatsApp falso: nenhuma chamada de rede, nenhuma mensagem real. */
    private static final class FakeSender implements WhatsAppMessageSender {
        final AtomicInteger calls = new AtomicInteger();
        volatile String id = "wamid.IT";
        volatile RuntimeException failure;
        volatile CountDownLatch hold;
        volatile Runnable onCall;

        @Override
        public String sendOrderReady(String phoneNumber, String customerName, String orderCode) {
            calls.incrementAndGet();
            if (onCall != null) {
                onCall.run();
            }
            CountDownLatch latch = hold;
            if (latch != null) {
                try {
                    latch.await(15, TimeUnit.SECONDS);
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
}
