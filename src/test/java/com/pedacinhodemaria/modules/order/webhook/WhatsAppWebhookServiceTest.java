package com.pedacinhodemaria.modules.order.webhook;

import com.pedacinhodemaria.modules.order.domain.WhatsAppDeliveryStatus;
import com.pedacinhodemaria.modules.order.domain.WhatsAppOptOutSource;
import com.pedacinhodemaria.modules.order.service.DeliveryStatusStore;
import com.pedacinhodemaria.modules.order.service.WhatsAppOptOutStore;
import com.pedacinhodemaria.modules.order.webhook.WhatsAppWebhookService.Outcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Orquestração do processamento do webhook com dublês em memória. O dublê do registro reproduz a regra do banco
 * (atualização condicional atômica por id de mensagem e rank), para exercitar repetição, ordem e concorrência; a regra
 * no MongoDB real é exercitada por WhatsAppWebhookMongoIntegrationTest. O serviço não tem acesso a pedidos.
 */
class WhatsAppWebhookServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-09T12:00:00Z");

    private final FakeDeliveryStore deliveries = new FakeDeliveryStore();
    private final FakeOptOutStore optOuts = new FakeOptOutStore();
    private WhatsAppWebhookService service;

    @BeforeEach
    void setUp() {
        service = new WhatsAppWebhookService(deliveries, optOuts, Clock.fixed(NOW, ZoneOffset.UTC));
        deliveries.attempt("PM-AAAAAAAA", "wamid.A1");
    }

    private static byte[] statuses(String... statusJson) {
        return ("{\"object\":\"whatsapp_business_account\",\"entry\":[{\"changes\":[{\"field\":\"messages\",\"value\":{\"statuses\":["
                + String.join(",", statusJson) + "]}}]}]}").getBytes(StandardCharsets.UTF_8);
    }

    private static String status(String id, String status, String order) {
        return "{\"id\":\"" + id + "\",\"status\":\"" + status + "\",\"timestamp\":\"1762690000\",\"biz_opaque_callback_data\":\"" + order + "\"}";
    }

    private static byte[] reply(String from, String body) {
        return ("{\"object\":\"whatsapp_business_account\",\"entry\":[{\"changes\":[{\"field\":\"messages\",\"value\":{\"messages\":[{\"from\":\""
                + from + "\",\"type\":\"text\",\"text\":{\"body\":\"" + body + "\"}}]}}]}]}").getBytes(StandardCharsets.UTF_8);
    }

    // ---------- estados e ordem ----------

    @Test
    void theNormalSequenceSentDeliveredReadAdvancesTheStatusAndAcknowledges() {
        assertThat(service.process(statuses(status("wamid.A1", "sent", "PM-AAAAAAAA")))).isEqualTo(Outcome.OK);
        assertThat(deliveries.status("PM-AAAAAAAA")).isEqualTo(WhatsAppDeliveryStatus.SENT);
        assertThat(service.process(statuses(status("wamid.A1", "delivered", "PM-AAAAAAAA")))).isEqualTo(Outcome.OK);
        assertThat(deliveries.status("PM-AAAAAAAA")).isEqualTo(WhatsAppDeliveryStatus.DELIVERED);
        assertThat(service.process(statuses(status("wamid.A1", "read", "PM-AAAAAAAA")))).isEqualTo(Outcome.OK);
        assertThat(deliveries.status("PM-AAAAAAAA")).isEqualTo(WhatsAppDeliveryStatus.READ);
    }

    @Test
    void aRepeatedEventIsAcknowledgedAndChangesNothing() {
        service.process(statuses(status("wamid.A1", "delivered", "PM-AAAAAAAA")));
        int writes = deliveries.writes.get();

        assertThat(service.process(statuses(status("wamid.A1", "delivered", "PM-AAAAAAAA")))).isEqualTo(Outcome.OK);

        assertThat(deliveries.writes.get()).isEqualTo(writes);
    }

    @Test
    void aLateSentNeverTakesADeliveredMessageBackToSent() {
        service.process(statuses(status("wamid.A1", "delivered", "PM-AAAAAAAA")));

        assertThat(service.process(statuses(status("wamid.A1", "sent", "PM-AAAAAAAA")))).isEqualTo(Outcome.OK);

        assertThat(deliveries.status("PM-AAAAAAAA")).isEqualTo(WhatsAppDeliveryStatus.DELIVERED);
    }

    @Test
    void readArrivingBeforeDeliveredWinsAndTheLateDeliveredIsHarmless() {
        service.process(statuses(status("wamid.A1", "read", "PM-AAAAAAAA")));
        service.process(statuses(status("wamid.A1", "delivered", "PM-AAAAAAAA")));
        service.process(statuses(status("wamid.A1", "sent", "PM-AAAAAAAA")));

        assertThat(deliveries.status("PM-AAAAAAAA")).isEqualTo(WhatsAppDeliveryStatus.READ);
    }

    @Test
    void aFailureAfterSentIsRecordedWithItsErrorCodeButNeverErasesADelivery() {
        service.process(statuses(status("wamid.A1", "sent", "PM-AAAAAAAA")));
        byte[] failed = statuses("{\"id\":\"wamid.A1\",\"status\":\"failed\",\"timestamp\":\"1762690010\",\"biz_opaque_callback_data\":\"PM-AAAAAAAA\","
                + "\"errors\":[{\"code\":131026,\"title\":\"x\"}]}");

        service.process(failed);
        assertThat(deliveries.status("PM-AAAAAAAA")).isEqualTo(WhatsAppDeliveryStatus.FAILED);
        assertThat(deliveries.errorCode("PM-AAAAAAAA")).isEqualTo("131026");

        service.process(statuses(status("wamid.A1", "delivered", "PM-AAAAAAAA")));
        service.process(failed);
        assertThat(deliveries.status("PM-AAAAAAAA")).as("entregue vence a falha tardia").isEqualTo(WhatsAppDeliveryStatus.DELIVERED);
    }

    // ---------- correlação ----------

    @Test
    void aMessageFromAPreviousAttemptNeverUpdatesTheCurrentOne() {
        deliveries.attempt("PM-AAAAAAAA", "wamid.A2"); // reenvio confirmado: a tentativa atual passou a ser wamid.A2

        assertThat(service.process(statuses(status("wamid.A1", "delivered", "PM-AAAAAAAA")))).isEqualTo(Outcome.OK);

        assertThat(deliveries.status("PM-AAAAAAAA")).as("o evento era da tentativa anterior").isNull();
        service.process(statuses(status("wamid.A2", "delivered", "PM-AAAAAAAA")));
        assertThat(deliveries.status("PM-AAAAAAAA")).isEqualTo(WhatsAppDeliveryStatus.DELIVERED);
    }

    @Test
    void anUnknownMessageOrOrderIsAcknowledgedWithoutRetriesAndWritesNothing() {
        assertThat(service.process(statuses(status("wamid.OUTRO", "delivered", "PM-AAAAAAAA")))).isEqualTo(Outcome.OK);
        assertThat(service.process(statuses(status("wamid.A1", "delivered", "PM-NAOEXISTE")))).isEqualTo(Outcome.OK);

        assertThat(deliveries.writes.get()).isZero();
    }

    @Test
    void anEventForAnotherOrdersCodeCannotTouchThisOrdersAttempt() {
        deliveries.attempt("PM-BBBBBBBB", "wamid.B1");

        service.process(statuses(status("wamid.A1", "read", "PM-BBBBBBBB")));

        assertThat(deliveries.status("PM-BBBBBBBB")).as("o id da mensagem pertence ao outro pedido").isNull();
        assertThat(deliveries.status("PM-AAAAAAAA")).isNull();
    }

    @Test
    void anAttemptStillBeingRecordedAsksTheProviderToRedeliverLater() {
        deliveries.pending("PM-CCCCCCCC");

        assertThat(service.process(statuses(status("wamid.C1", "sent", "PM-CCCCCCCC")))).isEqualTo(Outcome.RETRY_LATER);

        deliveries.attempt("PM-CCCCCCCC", "wamid.C1");
        assertThat(service.process(statuses(status("wamid.C1", "sent", "PM-CCCCCCCC")))).isEqualTo(Outcome.OK);
        assertThat(deliveries.status("PM-CCCCCCCC")).isEqualTo(WhatsAppDeliveryStatus.SENT);
    }

    // ---------- falhas de persistência ----------

    @Test
    void aFailedWriteIsNotAcknowledgedSoTheProviderRedeliversAndTheRedeliveryWorks() {
        deliveries.failNext = 1;

        assertThat(service.process(statuses(status("wamid.A1", "delivered", "PM-AAAAAAAA")))).isEqualTo(Outcome.RETRY_LATER);
        assertThat(deliveries.status("PM-AAAAAAAA")).isNull();

        assertThat(service.process(statuses(status("wamid.A1", "delivered", "PM-AAAAAAAA")))).isEqualTo(Outcome.OK);
        assertThat(deliveries.status("PM-AAAAAAAA")).isEqualTo(WhatsAppDeliveryStatus.DELIVERED);
    }

    @Test
    void oneFailingEventDoesNotStopTheRestOfTheBatch() {
        deliveries.attempt("PM-BBBBBBBB", "wamid.B1");
        deliveries.failFor = "PM-AAAAAAAA";

        Outcome outcome = service.process(statuses(status("wamid.A1", "read", "PM-AAAAAAAA"), status("wamid.B1", "read", "PM-BBBBBBBB")));

        assertThat(outcome).isEqualTo(Outcome.RETRY_LATER);
        assertThat(deliveries.status("PM-BBBBBBBB")).as("o evento saudável do lote foi gravado").isEqualTo(WhatsAppDeliveryStatus.READ);
    }

    // ---------- payloads inválidos e irrelevantes ----------

    @Test
    void bodiesThatAreNotAJsonObjectAreRejectedWithoutBeingRetriedForever() {
        for (String body : new String[]{"", "   ", "isso não é json", "{\"object\":", "[1,2]", "\"texto\"", "42", "null"}) {
            assertThat(service.process(body.getBytes(StandardCharsets.UTF_8))).as("corpo: " + body).isEqualTo(Outcome.BAD_REQUEST);
        }
        assertThat(deliveries.writes.get()).isZero();
    }

    @Test
    void validJsonThatCarriesNothingWeTrackIsAcknowledged() {
        for (String body : new String[]{"{}", "{\"object\":\"page\"}", "{\"object\":\"whatsapp_business_account\",\"entry\":[]}",
                "{\"object\":\"whatsapp_business_account\",\"entry\":[{\"changes\":[{\"field\":\"message_template_status_update\",\"value\":{}}]}]}"}) {
            assertThat(service.process(body.getBytes(StandardCharsets.UTF_8))).as(body).isEqualTo(Outcome.OK);
        }
    }

    @Test
    void incompleteStatusEventsAreAcknowledgedAndIgnored() {
        byte[] body = statuses("{\"status\":\"delivered\"}", "{\"id\":\"wamid.A1\"}", status("wamid.A1", "deleted", "PM-AAAAAAAA"));

        assertThat(service.process(body)).isEqualTo(Outcome.OK);
        assertThat(deliveries.writes.get()).isZero();
    }

    // ---------- revogação pelo canal WhatsApp ----------

    @Test
    void aCustomersStopRequestRecordsTheOptOutWithoutAnyContent() {
        assertThat(service.process(reply("5521999998888", "PARAR"))).isEqualTo(Outcome.OK);

        assertThat(optOuts.keys).containsExactly("2199998888");
        assertThat(optOuts.sources).containsExactly(WhatsAppOptOutSource.CUSTOMER_REPLY);
        assertThat(optOuts.recordedBy).containsExactly((String) null);
    }

    @Test
    void theSameStopRequestDeliveredTwiceIsIdempotent() {
        service.process(reply("5521999998888", "PARAR"));
        service.process(reply("5521999998888", "parar"));

        assertThat(optOuts.keys).hasSize(1);
    }

    @Test
    void aRegularReplyNeverRevokesAnything() {
        service.process(reply("5521999998888", "meu pedido está pronto?"));

        assertThat(optOuts.keys).isEmpty();
    }

    @Test
    void aFailureToRecordTheOptOutIsNotAcknowledged() {
        optOuts.fail = true;

        assertThat(service.process(reply("5521999998888", "PARAR"))).isEqualTo(Outcome.RETRY_LATER);

        optOuts.fail = false;
        assertThat(service.process(reply("5521999998888", "PARAR"))).isEqualTo(Outcome.OK);
        assertThat(optOuts.keys).containsExactly("2199998888");
    }

    // ---------- concorrência ----------

    @Test
    void concurrentEventsInAnyOrderConvergeToTheMostAdvancedStatus() throws Exception {
        List<String> events = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            events.add("sent");
            events.add("delivered");
            events.add("read");
            events.add("sent");
            events.add("delivered");
        }
        for (long seed = 1; seed <= 25; seed++) {
            FakeDeliveryStore store = new FakeDeliveryStore();
            store.attempt("PM-AAAAAAAA", "wamid.A1");
            WhatsAppWebhookService concurrent = new WhatsAppWebhookService(store, optOuts, Clock.fixed(NOW, ZoneOffset.UTC));
            List<String> shuffled = new ArrayList<>(events);
            Collections.shuffle(shuffled, new Random(seed));

            ExecutorService pool = Executors.newFixedThreadPool(12);
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Outcome>> futures = new ArrayList<>();
            for (String event : shuffled) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return concurrent.process(statuses(status("wamid.A1", event, "PM-AAAAAAAA")));
                }));
            }
            start.countDown();
            for (Future<Outcome> future : futures) {
                assertThat(future.get(10, TimeUnit.SECONDS)).isEqualTo(Outcome.OK);
            }
            pool.shutdownNow();

            assertThat(store.status("PM-AAAAAAAA")).as("semente " + seed).isEqualTo(WhatsAppDeliveryStatus.READ);
        }
    }

    // ---------- dublês ----------

    private static final class FakeOptOutStore implements WhatsAppOptOutStore {
        final Set<String> keys = new HashSet<>();
        final List<WhatsAppOptOutSource> sources = new ArrayList<>();
        final List<String> recordedBy = new ArrayList<>();
        volatile boolean fail;

        @Override
        public synchronized boolean isOptedOut(String phoneKey) {
            return keys.contains(phoneKey);
        }

        @Override
        public synchronized void optOut(String phoneKey, Instant at, WhatsAppOptOutSource source, String by, String orderCode) {
            if (fail) {
                throw new IllegalStateException("mongo indisponível");
            }
            if (keys.add(phoneKey)) {
                sources.add(source);
                recordedBy.add(by);
            }
        }
    }

    /** Reproduz a atualização condicional do banco: mesmo pedido, mesmo id de mensagem, rank maior. */
    private static final class FakeDeliveryStore implements DeliveryStatusStore {
        private final Map<String, String> currentMessage = new HashMap<>();
        private final Set<String> pendingOrders = new HashSet<>();
        private final Map<String, WhatsAppDeliveryStatus> statusByOrder = new HashMap<>();
        private final Map<String, String> errorByOrder = new HashMap<>();
        final java.util.concurrent.atomic.AtomicInteger writes = new java.util.concurrent.atomic.AtomicInteger();
        volatile int failNext;
        volatile String failFor;

        synchronized void attempt(String order, String messageId) {
            currentMessage.put(order, messageId);
            pendingOrders.remove(order);
            statusByOrder.remove(order);
            errorByOrder.remove(order);
        }

        synchronized void pending(String order) {
            pendingOrders.add(order);
        }

        synchronized WhatsAppDeliveryStatus status(String order) {
            return statusByOrder.get(order);
        }

        synchronized String errorCode(String order) {
            return errorByOrder.get(order);
        }

        @Override
        public synchronized Result apply(String orderCode, String messageId, WhatsAppDeliveryStatus status, Instant eventAt,
                                         String errorCode, Instant now, Duration pendingWindow) {
            if (failNext > 0) {
                failNext--;
                throw new IllegalStateException("mongo indisponível");
            }
            if (orderCode.equals(failFor)) {
                throw new IllegalStateException("mongo indisponível");
            }
            if (messageId.equals(currentMessage.get(orderCode))) {
                WhatsAppDeliveryStatus current = statusByOrder.get(orderCode);
                if (status.supersedes(current == null ? null : current.rank())) {
                    statusByOrder.put(orderCode, status);
                    if (errorCode != null) {
                        errorByOrder.put(orderCode, errorCode);
                    } else {
                        errorByOrder.remove(orderCode);
                    }
                    writes.incrementAndGet();
                    return Result.APPLIED;
                }
                return Result.DUPLICATE_OR_STALE;
            }
            return pendingOrders.contains(orderCode) ? Result.PENDING_ATTEMPT : Result.UNKNOWN_MESSAGE;
        }
    }
}
