package com.pedacinhodemaria.modules.order.webhook;

import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.domain.OrderType;
import com.pedacinhodemaria.modules.order.domain.ReadyNotification;
import com.pedacinhodemaria.modules.order.domain.ReadyNotificationState;
import com.pedacinhodemaria.modules.order.domain.WhatsAppConsent;
import com.pedacinhodemaria.modules.order.domain.WhatsAppOptOutSource;
import com.pedacinhodemaria.modules.order.repository.OrderRepository;
import com.pedacinhodemaria.modules.order.service.DeliveryStatusStore;
import com.pedacinhodemaria.modules.order.service.PhoneNumberNormalizer;
import com.pedacinhodemaria.modules.order.service.ReadyNotificationStore;
import com.pedacinhodemaria.modules.order.service.SendOrderReadyWhatsAppMessageUseCase;
import com.pedacinhodemaria.modules.order.service.WhatsAppCloudApiMessageSender;
import com.pedacinhodemaria.modules.order.service.WhatsAppLogFields;
import com.pedacinhodemaria.modules.order.service.WhatsAppOptOutStore;
import com.pedacinhodemaria.testsupport.logging.LogCapture;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Montagem pelo Spring (sem contexto completo e sem banco): os três componentes leem o mesmo app.whatsapp.app-secret
 * pelo construtor @Autowired e registram a mesma mref para a mesma mensagem. O provedor é um servidor HTTP local;
 * nenhuma chamada externa. Valores fictícios.
 */
class WhatsAppLogReferenceWiringTest {

    private static final String SECRET = "app-secret-ficticio-0001-aaaaaaaa";
    private static final String CODE = "PM-K7R2M9QX";
    private static final String PHONE = "11987654321";
    private static final String WAMID = "wamid.HBgNNTUxMTk4NzY1NDMyMRUCABIYFDNBRkFLRUZBS0VGQUtFRkFLRQA=";
    private static final Instant NOW = Instant.parse("2026-11-09T12:00:00Z");
    private static final Pattern MREF = Pattern.compile("mref=(\\S+)");

    private HttpServer server;
    private String apiUrl;

    @BeforeEach
    void startProvider() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] body = ("{\"messages\":[{\"id\":\"" + WAMID + "\"}]}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        apiUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/v99.0";
    }

    @AfterEach
    void stopProvider() {
        server.stop(0);
    }

    private ApplicationContextRunner runner() {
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
        return new ApplicationContextRunner()
                .withBean(OrderRepository.class, () -> repository)
                .withBean(ReadyNotificationStore.class, SingleRecordStore::new)
                .withBean(WhatsAppOptOutStore.class, NoOptOuts::new)
                .withBean(DeliveryStatusStore.class, () -> (orderCode, id, status, at, error, now, window)
                        -> DeliveryStatusStore.Result.UNKNOWN_MESSAGE)
                .withBean(PhoneNumberNormalizer.class, PhoneNumberNormalizer::new)
                .withBean(Clock.class, () -> Clock.fixed(NOW, ZoneOffset.UTC))
                .withUserConfiguration(WhatsAppCloudApiMessageSender.class, SendOrderReadyWhatsAppMessageUseCase.class,
                        WhatsAppWebhookService.class)
                .withPropertyValues("app.whatsapp.enabled=true", "app.whatsapp.api-url=" + apiUrl,
                        "app.whatsapp.phone-number-id=12345", "app.whatsapp.access-token=TOKEN-FICTICIO-0123456789");
    }

    @Test
    void withTheAppSecretTheSenderTheUseCaseAndTheWebhookLogTheSameReference() {
        String expected = WhatsAppLogFields.fromAppSecret(SECRET).messageRef(WAMID);

        runner().withPropertyValues("app.whatsapp.app-secret=" + SECRET).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(refsAfterSendAndStatus(context.getBean(SendOrderReadyWhatsAppMessageUseCase.class),
                    context.getBean(WhatsAppWebhookService.class))).containsOnly(expected);
        });
    }

    @Test
    void withoutTheAppSecretTheApplicationStillStartsAndNoComponentCorrelates() {
        runner().run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(refsAfterSendAndStatus(context.getBean(SendOrderReadyWhatsAppMessageUseCase.class),
                    context.getBean(WhatsAppWebhookService.class))).containsOnly(WhatsAppLogFields.UNAVAILABLE);
        });
    }

    private static String[] refsAfterSendAndStatus(SendOrderReadyWhatsAppMessageUseCase useCase, WhatsAppWebhookService webhook) {
        try (LogCapture senderLog = LogCapture.of(WhatsAppCloudApiMessageSender.class);
             LogCapture useCaseLog = LogCapture.of(SendOrderReadyWhatsAppMessageUseCase.class);
             LogCapture webhookLog = LogCapture.of(WhatsAppWebhookService.class)) {
            useCase.execute(CODE, false, "ana");
            webhook.process(("{\"object\":\"whatsapp_business_account\",\"entry\":[{\"changes\":[{\"field\":\"messages\","
                    + "\"value\":{\"statuses\":[{\"id\":\"" + WAMID + "\",\"status\":\"delivered\",\"timestamp\":\"1762690000\","
                    + "\"biz_opaque_callback_data\":\"" + CODE + "\"}]}}]}]}").getBytes(StandardCharsets.UTF_8));

            for (LogCapture capture : new LogCapture[]{senderLog, useCaseLog, webhookLog}) {
                capture.assertNoneContain(CODE, PHONE, "55" + PHONE, WAMID, SECRET, "TOKEN-FICTICIO");
                capture.assertNoThrowable();
            }
            return new String[]{mref(senderLog, "WHATSAPP_ACCEPTED_BY_API"), mref(useCaseLog, "WHATSAPP_READY_ACCEPTED_BY_API"),
                    mref(webhookLog, "WHATSAPP_WEBHOOK_UNMATCHED")};
        }
    }

    private static String mref(LogCapture capture, String event) {
        String line = capture.messages().stream().filter(m -> m.startsWith(event + " ")).findFirst()
                .orElseThrow(() -> new AssertionError("evento ausente: " + event + " em " + capture.messages()));
        Matcher matcher = MREF.matcher(line);
        assertThat(matcher.find()).as(line).isTrue();
        return matcher.group(1);
    }

    private static final class NoOptOuts implements WhatsAppOptOutStore {
        @Override
        public boolean isOptedOut(String phoneKey) {
            return false;
        }

        @Override
        public void optOut(String phoneKey, Instant at, WhatsAppOptOutSource source, String recordedBy, String orderCode) {
            throw new UnsupportedOperationException();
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
