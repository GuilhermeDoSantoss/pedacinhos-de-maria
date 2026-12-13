package com.pedacinhodemaria.modules.order.controller;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pedacinhodemaria.config.SecurityConfig;
import com.pedacinhodemaria.modules.auth.domain.UserRole;
import com.pedacinhodemaria.modules.auth.security.JwtAuthenticationFilter;
import com.pedacinhodemaria.modules.auth.security.JwtService;
import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.domain.OrderType;
import com.pedacinhodemaria.modules.order.domain.ReadyNotification;
import com.pedacinhodemaria.modules.order.domain.ReadyNotificationState;
import com.pedacinhodemaria.modules.order.domain.WhatsAppConsent;
import com.pedacinhodemaria.modules.order.domain.WhatsAppOptOutSource;
import com.pedacinhodemaria.modules.order.repository.OrderRepository;
import com.pedacinhodemaria.modules.order.service.CreateOrderUseCase;
import com.pedacinhodemaria.modules.order.service.OrderQueryService;
import com.pedacinhodemaria.modules.order.service.PhoneNumberNormalizer;
import com.pedacinhodemaria.modules.order.service.PickupTimePolicy;
import com.pedacinhodemaria.modules.order.service.ReadyNotificationStore;
import com.pedacinhodemaria.modules.order.service.RevokeWhatsAppConsentUseCase;
import com.pedacinhodemaria.modules.order.service.SendOrderReadyWhatsAppMessageUseCase;
import com.pedacinhodemaria.modules.order.service.WhatsAppMessageSender;
import com.pedacinhodemaria.modules.order.service.WhatsAppOptOutStore;
import com.pedacinhodemaria.shared.dto.ApiError;
import com.pedacinhodemaria.shared.exception.GlobalExceptionHandler;
import com.pedacinhodemaria.shared.exception.ReadyNotificationNotRecordedException;
import com.pedacinhodemaria.testsupport.logging.LogCapture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Conversão real nos controllers, com os use cases DE VERDADE (dublês em memória para banco e provedor) dentro do
 * slice do Spring MVC com a segurança real: casos A, B, C e D com a mesma resposta de antes, sem nenhum envio, gravação
 * ou mudança de estado a mais, com os logs do fluxo (E2b) preservados e sem dado sensível em log algum. Valores
 * fictícios.
 */
@WebMvcTest(controllers = {OrderController.class, WhatsAppConsentController.class})
@Import({SecurityConfig.class, JwtAuthenticationFilter.class, JwtService.class, GlobalExceptionHandler.class,
        WhatsAppErrorResponses.class, WhatsAppEndpointConversionMvcTest.Wiring.class})
@ActiveProfiles("test")
class WhatsAppEndpointConversionMvcTest {

    private static final String CODE = "PM-K7R2M9QX";
    private static final String MASKED = "PM-*****9QX";
    private static final String READY = "/api/v1/orders/" + CODE + "/whatsapp-ready-message";
    private static final String OPT_OUT = "/api/v1/orders/" + CODE + "/whatsapp-opt-out";
    private static final String SECRET = "app-secret-ficticio-0001-aaaaaaaa";
    private static final String PHONE = "11987654321";
    private static final String WA_ID = "5511987654321";
    private static final String WAMID = "wamid.HBgNNTUxMTk4NzY1NDMyMRUCABIYFDNBRkFLRUZBS0VGQUtFRkFLRQA=";
    private static final String TOKEN = "TOKEN-FICTICIO-0123456789";
    private static final String INFRA = "E11000 dup key: { _id: \"" + PHONE + "\" } cluster0.segredo.mongodb.net "
            + CODE + " " + WAMID + " " + WA_ID + " Bearer " + TOKEN + " {\"body\":\"PARAR\"}";

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtService jwtService;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private World world;

    @MockBean private CreateOrderUseCase createOrderUseCase;
    @MockBean private OrderQueryService orderQueryService;
    @MockBean private PickupTimePolicy pickupTimePolicy;

    private LogCapture adviceLog;
    private LogCapture globalLog;
    private LogCapture sendLog;
    private LogCapture revokeLog;

    @TestConfiguration
    static class Wiring {
        @Bean
        World world() {
            return new World();
        }

        @Bean
        SendOrderReadyWhatsAppMessageUseCase sendOrderReadyWhatsAppMessageUseCase(World world) {
            return new SendOrderReadyWhatsAppMessageUseCase(world.repository(), world.store, world.optOuts, world.sender,
                    new PhoneNumberNormalizer(), Clock.fixed(World.NOW, ZoneOffset.UTC), SECRET);
        }

        @Bean
        RevokeWhatsAppConsentUseCase revokeWhatsAppConsentUseCase(World world) {
            return new RevokeWhatsAppConsentUseCase(world.repository(), world.optOuts, new PhoneNumberNormalizer(),
                    Clock.fixed(World.NOW, ZoneOffset.UTC));
        }
    }

    @BeforeEach
    void setUp() {
        world.reset();
        startCaptures();
    }

    @AfterEach
    void tearDown() {
        stopCaptures();
    }

    private void startCaptures() {
        adviceLog = LogCapture.of(WhatsAppErrorResponses.class);
        globalLog = LogCapture.of(GlobalExceptionHandler.class);
        sendLog = LogCapture.of(SendOrderReadyWhatsAppMessageUseCase.class);
        revokeLog = LogCapture.of(RevokeWhatsAppConsentUseCase.class);
    }

    private void stopCaptures() {
        adviceLog.close();
        globalLog.close();
        sendLog.close();
        revokeLog.close();
    }

    // ---------- A. falha antes de chamar a Meta ----------

    @Test
    void caseA_aFailedRecheckAfterTheClaimAnswersTheSame500AndNothingIsSent() throws Exception {
        world.failOrderReadNumber = 2;
        world.orderReadFailure = new IllegalStateException(INFRA, new RuntimeException(INFRA));
        Map<String, Object> expected = globalGeneric500(READY);

        MvcResult result = mockMvc.perform(post(READY).header("Authorization", kitchen())).andReturn();

        assertGeneric500(result, expected);
        assertThat(world.sender.calls.get()).isZero();
        assertThat(world.store.claims).hasSize(1);
        assertThat(world.store.record.getState()).isEqualTo(ReadyNotificationState.REJECTED);
        assertThat(world.store.record.getFailureCode()).isEqualTo("ORDER_RECHECK_FAILED");
        assertThat(line(sendLog, "WHATSAPP_READY_REFUSED")).contains("phase=RECHECK").contains("sendState=NOT_SENT");
        assertConvertedOnceAndSafe("READY_MESSAGE", "/api/v1/orders/{orderCode}/whatsapp-ready-message");
    }

    @Test
    void caseA_aFailureBeforeTheClaimAnswersTheSame500WithoutAnyRecord() throws Exception {
        world.failOrderReadNumber = 1;
        world.orderReadFailure = new IllegalStateException(INFRA);
        Map<String, Object> expected = globalGeneric500(READY);

        MvcResult result = mockMvc.perform(post(READY).header("Authorization", kitchen())).andReturn();

        assertGeneric500(result, expected);
        assertThat(world.sender.calls.get()).isZero();
        assertThat(world.store.claims).isEmpty();
        assertThat(world.store.record).isNull();
        assertConvertedOnceAndSafe("READY_MESSAGE", "/api/v1/orders/{orderCode}/whatsapp-ready-message");
    }

    // ---------- B. resultado desconhecido ----------

    @Test
    void caseB_anUnexpectedProviderFailureAnswersTheSame500AndKeepsTheResendPolicy() throws Exception {
        world.sender.failure = new IllegalStateException(INFRA, new RuntimeException(INFRA));
        Map<String, Object> expected = globalGeneric500(READY);

        MvcResult result = mockMvc.perform(post(READY).header("Authorization", kitchen())).andReturn();

        assertGeneric500(result, expected);
        assertThat(world.sender.calls.get()).isEqualTo(1);
        assertThat(world.store.record.getState()).isEqualTo(ReadyNotificationState.UNKNOWN);
        assertThat(line(sendLog, "WHATSAPP_READY_RESULT_UNKNOWN")).contains("sendState=UNKNOWN").doesNotContain("NOT_SENT");
        assertConvertedOnceAndSafe("READY_MESSAGE", "/api/v1/orders/{orderCode}/whatsapp-ready-message");

        stopCaptures();
        startCaptures();
        world.sender.failure = null;
        MvcResult again = mockMvc.perform(post(READY).header("Authorization", kitchen())).andReturn();

        assertThat(again.getResponse().getStatus()).as("repetir sem confirmação continua exigindo 428").isEqualTo(428);
        assertThat(world.sender.calls.get()).as("nenhum envio a mais").isEqualTo(1);
        assertThat(world.store.claims).hasSize(1);
        assertThat(globalLog.events()).isEmpty();
    }

    // ---------- C. aceita pela Meta, registro falhou ----------

    @Test
    void caseC_anAcceptedButUnrecordedMessageKeepsItsOwn500ThatSaysDoNotResend() throws Exception {
        world.sender.id = WAMID;
        world.store.finishFailure = new IllegalStateException(INFRA);
        Map<String, Object> expected = globalBusiness(new ReadyNotificationNotRecordedException(CODE), READY);

        MvcResult result = mockMvc.perform(post(READY).header("Authorization", kitchen())).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(500);
        assertThat(body(result)).isEqualTo(expected);
        assertThat((String) body(result).get("message")).contains("Não reenvie");
        assertThat(world.sender.calls.get()).isEqualTo(1);
        assertThat(world.store.record.getState()).isEqualTo(ReadyNotificationState.SENDING);
        assertThat(line(sendLog, "WHATSAPP_READY_ACCEPTED_BUT_NOT_RECORDED")).contains("mref=v1.")
                .contains("sendState=ACCEPTED_NOT_RECORDED");
        assertThat(globalLog.events()).isEmpty();
        assertThat(adviceLog.messages()).singleElement().asString().startsWith("WHATSAPP_HTTP_ERROR ")
                .contains("order=" + MASKED).contains("status=500").contains("type=ReadyNotificationNotRecordedException");
        assertAllLogsSafe();
    }

    // ---------- D. opt-out ----------

    @Test
    void caseD_aFailedOptOutWriteAnswersTheSame500AndRecordsNothingElse() throws Exception {
        world.optOuts.writeFailure = new IllegalStateException(INFRA, new RuntimeException(INFRA));
        Map<String, Object> expected = globalGeneric500(OPT_OUT);

        MvcResult result = mockMvc.perform(post(OPT_OUT).header("Authorization", kitchen())).andReturn();

        assertGeneric500(result, expected);
        assertThat(world.optOuts.writes).as("uma tentativa, nenhuma repetição").hasSize(1);
        assertThat(world.optOuts.recorded).isEmpty();
        assertThat(revokeLog.events()).as("sem registro de revogação que não aconteceu").isEmpty();
        assertConvertedOnceAndSafe("OPT_OUT", "/api/v1/orders/{orderCode}/whatsapp-opt-out");
    }

    @Test
    void caseD_aSuccessfulOptOutIsUnchanged() throws Exception {
        MvcResult result = mockMvc.perform(post(OPT_OUT).header("Authorization", kitchen())).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(204);
        assertThat(world.optOuts.recorded).hasSize(1);
        assertThat(line(revokeLog, "WHATSAPP_OPT_OUT_RECORDED")).contains("order=" + MASKED);
        assertThat(adviceLog.events()).isEmpty();
        assertThat(globalLog.events()).isEmpty();
        assertAllLogsSafe();
    }

    @Test
    void aSuccessfulSendIsUnchanged() throws Exception {
        world.sender.id = WAMID;

        MvcResult result = mockMvc.perform(post(READY).header("Authorization", kitchen())).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(204);
        assertThat(world.sender.calls.get()).isEqualTo(1);
        assertThat(world.store.record.getState()).isEqualTo(ReadyNotificationState.ACCEPTED);
        assertThat(adviceLog.events()).isEmpty();
        assertThat(globalLog.events()).isEmpty();
        assertAllLogsSafe();
    }

    // ---------- apoio ----------

    private void assertGeneric500(MvcResult result, Map<String, Object> expected) throws Exception {
        assertThat(result.getResponse().getStatus()).isEqualTo(500);
        assertThat(body(result)).isEqualTo(expected);
        assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8)).doesNotContain(PHONE)
                .doesNotContain("E11000").doesNotContain(WAMID).doesNotContain(TOKEN).doesNotContain("PARAR");
    }

    private void assertConvertedOnceAndSafe(String endpoint, String route) {
        assertThat(globalLog.events()).as("a falha convertida não chega ao handler global").isEmpty();
        assertThat(adviceLog.messages()).singleElement().asString().isEqualTo("WHATSAPP_HTTP_FAILURE route=" + route
                + " order=" + MASKED + " status=500 endpoint=" + endpoint + " errorType=" + errorTypeOf(adviceLog));
        assertThat(errorTypeOf(adviceLog)).startsWith("IllegalStateException@");
        assertAllLogsSafe();
    }

    private static String errorTypeOf(LogCapture capture) {
        String message = capture.messages().get(0);
        return message.substring(message.indexOf("errorType=") + "errorType=".length());
    }

    private void assertAllLogsSafe() {
        for (LogCapture capture : new LogCapture[]{adviceLog, globalLog, sendLog, revokeLog}) {
            capture.assertNoneContain(CODE, PHONE, WA_ID, WAMID, TOKEN, SECRET, "E11000", "cluster0", "segredo",
                    "PARAR", "Bearer", "/api/v1/orders/" + CODE, "\r", "\n");
            capture.assertNoThrowable();
        }
    }

    private static String line(LogCapture capture, String event) {
        return capture.messages().stream().filter(m -> m.startsWith(event + " ")).findFirst()
                .orElseThrow(() -> new AssertionError("evento ausente: " + event + " em " + capture.messages()));
    }

    private Map<String, Object> globalGeneric500(String uri) {
        return reference(new GlobalExceptionHandler().handleUnexpected(new IllegalStateException("referência"),
                new MockHttpServletRequest("POST", uri)));
    }

    private Map<String, Object> globalBusiness(com.pedacinhodemaria.shared.exception.BusinessException failure, String uri) {
        return reference(new GlobalExceptionHandler().handleBusinessException(failure, new MockHttpServletRequest("POST", uri)));
    }

    /** A chamada de referência ao handler global também loga: as capturas são reabertas antes da requisição real. */
    private Map<String, Object> reference(ResponseEntity<ApiError> response) {
        Map<String, Object> body = withoutTimestamp(objectMapper.convertValue(response.getBody(), new TypeReference<>() { }));
        stopCaptures();
        startCaptures();
        return body;
    }

    private Map<String, Object> body(MvcResult result) throws Exception {
        return withoutTimestamp(objectMapper.readValue(result.getResponse().getContentAsString(StandardCharsets.UTF_8),
                new TypeReference<>() { }));
    }

    private static Map<String, Object> withoutTimestamp(Map<String, Object> body) {
        Map<String, Object> copy = new LinkedHashMap<>(body);
        assertThat(copy.remove("timestamp")).isNotNull();
        return copy;
    }

    private String kitchen() {
        return "Bearer " + jwtService.generateToken("teste@exemplo.com", UserRole.KITCHEN);
    }

    // ---------- dublês (banco e provedor em memória) ----------

    static final class World {
        static final Instant NOW = Instant.parse("2026-11-09T12:00:00Z");

        final Store store = new Store();
        final OptOuts optOuts = new OptOuts();
        final Sender sender = new Sender();
        final AtomicInteger orderReads = new AtomicInteger();
        volatile int failOrderReadNumber;
        volatile RuntimeException orderReadFailure;

        void reset() {
            store.reset();
            optOuts.reset();
            sender.reset();
            orderReads.set(0);
            failOrderReadNumber = 0;
            orderReadFailure = null;
        }

        OrderRepository repository() {
            WhatsAppConsent consent = new WhatsAppConsent(Instant.parse("2026-11-09T11:00:00Z"),
                    WhatsAppConsent.SOURCE_CUSTOMER_APP, WhatsAppConsent.TEXT_VERSION_V1);
            Order order = Order.builder().orderCode(CODE).status(OrderStatus.READY).phoneNumber(PHONE)
                    .customerName("Maria Silva").orderType(OrderType.TAKEAWAY).whatsappConsent(consent)
                    .createdAt(NOW.minus(java.time.Duration.ofHours(1))).build();
            return (OrderRepository) Proxy.newProxyInstance(OrderRepository.class.getClassLoader(),
                    new Class<?>[]{OrderRepository.class}, (proxy, method, args) -> {
                        if (method.getName().equals("findByOrderCode")) {
                            if (orderReads.incrementAndGet() == failOrderReadNumber) {
                                throw orderReadFailure;
                            }
                            return Optional.of(order);
                        }
                        throw new UnsupportedOperationException(method.getName());
                    });
        }
    }

    static final class Sender implements WhatsAppMessageSender {
        final AtomicInteger calls = new AtomicInteger();
        volatile String id;
        volatile RuntimeException failure;

        void reset() {
            calls.set(0);
            id = "wamid.PADRAO";
            failure = null;
        }

        @Override
        public String sendOrderReady(String phoneNumber, String customerName, String orderCode) {
            calls.incrementAndGet();
            if (failure != null) {
                throw failure;
            }
            return id;
        }
    }

    static final class OptOuts implements WhatsAppOptOutStore {
        final List<String> writes = new ArrayList<>();
        final List<String> recorded = new ArrayList<>();
        volatile RuntimeException writeFailure;

        synchronized void reset() {
            writes.clear();
            recorded.clear();
            writeFailure = null;
        }

        @Override
        public synchronized boolean isOptedOut(String phoneKey) {
            return recorded.contains(phoneKey);
        }

        @Override
        public synchronized void optOut(String phoneKey, Instant at, WhatsAppOptOutSource source, String recordedBy,
                                        String orderCode) {
            writes.add(phoneKey);
            if (writeFailure != null) {
                throw writeFailure;
            }
            recorded.add(phoneKey);
        }
    }

    static final class Store implements ReadyNotificationStore {
        final List<String> claims = new ArrayList<>();
        final Map<String, Integer> finishes = new HashMap<>();
        volatile ReadyNotification record;
        volatile RuntimeException finishFailure;

        synchronized void reset() {
            claims.clear();
            finishes.clear();
            record = null;
            finishFailure = null;
        }

        @Override
        public synchronized Optional<ReadyNotification> find(String orderCode) {
            return Optional.ofNullable(record);
        }

        @Override
        public synchronized boolean claim(String orderCode, String claimId, Instant now, Duration lease,
                                          boolean resendConfirmed, String confirmedBy) {
            ReadyNotification current = record;
            boolean eligible = current == null || current.getState() == ReadyNotificationState.REJECTED || resendConfirmed;
            if (!eligible) {
                return false;
            }
            claims.add(claimId);
            record = new ReadyNotification(orderCode, ReadyNotificationState.SENDING, claimId, now, null, null, null,
                    current == null ? 1 : current.getAttempts() + 1, null, null);
            return true;
        }

        @Override
        public synchronized boolean finish(String orderCode, String claimId, ReadyNotificationState state,
                                           String providerMessageId, String failureCode, Instant now) {
            finishes.merge(state.name(), 1, Integer::sum);
            if (finishFailure != null && state == ReadyNotificationState.ACCEPTED) {
                throw finishFailure;
            }
            record = new ReadyNotification(orderCode, state, claimId, record.getClaimedAt(), now, providerMessageId,
                    failureCode, record.getAttempts(), null, null);
            return true;
        }
    }
}
