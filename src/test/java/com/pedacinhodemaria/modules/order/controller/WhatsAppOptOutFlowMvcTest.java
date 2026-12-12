package com.pedacinhodemaria.modules.order.controller;

import com.pedacinhodemaria.config.SecurityConfig;
import com.pedacinhodemaria.modules.auth.domain.UserRole;
import com.pedacinhodemaria.modules.auth.security.JwtAuthenticationFilter;
import com.pedacinhodemaria.modules.auth.security.JwtService;
import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.domain.OrderType;
import com.pedacinhodemaria.modules.order.domain.PaymentMethod;
import com.pedacinhodemaria.modules.order.domain.PaymentMode;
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
import com.pedacinhodemaria.shared.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import javax.crypto.SecretKey;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Fluxo HTTP completo do opt-out pela equipe, com os use cases DE VERDADE (revogação e envio) e dublês em memória
 * para banco e provedor, dentro do slice do Spring MVC com a segurança real: revogar em qualquer estado do pedido e,
 * depois disso, nenhum envio ao telefone, nem no mesmo pedido, nem em outro pedido com o mesmo telefone, nem com
 * confirmação de reenvio. Nenhuma mensagem real é enviada; valores fictícios.
 *
 * A idempotência do dublê imita o upsert com setOnInsert do Mongo; a prova no MongoDB real fica no CI.
 */
@WebMvcTest(controllers = {OrderController.class, WhatsAppConsentController.class})
@Import({SecurityConfig.class, JwtAuthenticationFilter.class, JwtService.class, GlobalExceptionHandler.class,
        WhatsAppErrorResponses.class, WhatsAppOptOutFlowMvcTest.Wiring.class})
@ActiveProfiles("test")
class WhatsAppOptOutFlowMvcTest {

    private static final String CODE = "PM-K7R2M9QX";
    private static final String OTHER_CODE = "PM-H4T8W2ZN";
    private static final String PHONE = "21999998888";
    private static final String SAME_PHONE_FORMATTED = "(21) 99999-8888";
    private static final String PHONE_KEY = "2199998888";
    private static final String SECRET = "app-secret-ficticio-0001-aaaaaaaa";

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtService jwtService;
    @Autowired private World world;
    @Value("${jwt.secret}") private String jwtSecret;

    @MockBean private CreateOrderUseCase createOrderUseCase;
    @MockBean private OrderQueryService orderQueryService;
    @MockBean private PickupTimePolicy pickupTimePolicy;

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
    }

    // ---------- revogação em todos os estados ----------

    @ParameterizedTest
    @EnumSource(OrderStatus.class)
    void kitchenRevokesInEveryOrderStatusWithoutTouchingTheOrder(OrderStatus status) throws Exception {
        Order order = world.put(CODE, status, PHONE);
        String before = fingerprint(order);

        MvcResult result = perform(post(optOut(CODE)), UserRole.KITCHEN);

        assertThat(result.getResponse().getStatus()).isEqualTo(204);
        assertThat(world.optOuts.records).singleElement().satisfies(record -> {
            assertThat(record[0]).isEqualTo(PHONE_KEY);
            assertThat(record[1]).isEqualTo(WhatsAppOptOutSource.STAFF);
            assertThat(record[2]).isEqualTo("teste@exemplo.com");
            assertThat(record[3]).isEqualTo(CODE);
        });
        assertThat(fingerprint(order)).as("estado e dados financeiros do pedido intactos").isEqualTo(before);
        assertThat(world.repositoryCalls).containsOnly("findByOrderCode");
        assertThat(world.sender.calls.get()).isZero();
    }

    @ParameterizedTest
    @EnumSource(value = OrderStatus.class, names = {"DELIVERED", "CANCELLED"})
    void ownerRevokesInTerminalStates(OrderStatus status) throws Exception {
        world.put(CODE, status, PHONE);

        assertThat(perform(post(optOut(CODE)), UserRole.OWNER).getResponse().getStatus()).isEqualTo(204);
        assertThat(world.optOuts.isOptedOut(PHONE_KEY)).isTrue();
    }

    @Test
    void repeatingTheRevocationAnswers204AgainAndKeepsASingleRecord() throws Exception {
        world.put(CODE, OrderStatus.DELIVERED, PHONE);

        assertThat(perform(post(optOut(CODE)), UserRole.KITCHEN).getResponse().getStatus()).isEqualTo(204);
        assertThat(perform(post(optOut(CODE)), UserRole.OWNER).getResponse().getStatus()).isEqualTo(204);

        assertThat(world.optOuts.writes.get()).isEqualTo(2);
        assertThat(world.optOuts.records).singleElement().satisfies(record -> assertThat(record[2]).isEqualTo("teste@exemplo.com"));
    }

    @Test
    void anOrderWithoutAUsablePhoneAnswers422AndRecordsNothing() throws Exception {
        world.put(CODE, OrderStatus.DELIVERED, null);
        world.put(OTHER_CODE, OrderStatus.CANCELLED, "123");

        MvcResult missing = perform(post(optOut(CODE)), UserRole.KITCHEN);
        MvcResult invalid = perform(post(optOut(OTHER_CODE)), UserRole.KITCHEN);

        assertThat(missing.getResponse().getStatus()).isEqualTo(422);
        assertThat(invalid.getResponse().getStatus()).isEqualTo(422);
        assertThat(missing.getResponse().getContentAsString(StandardCharsets.UTF_8)).contains("telefone de contato válido");
        assertThat(world.optOuts.writes.get()).isZero();
    }

    @Test
    void aFailedWriteAnswersTheGeneric500AndDoesNotBlockLaterSendsByMistake() throws Exception {
        world.put(CODE, OrderStatus.READY, PHONE);
        world.optOuts.failure = new IllegalStateException("falha fictícia de gravação");

        MvcResult result = perform(post(optOut(CODE)), UserRole.KITCHEN);

        assertThat(result.getResponse().getStatus()).isEqualTo(500);
        assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .contains(WhatsAppErrorResponses.GENERIC_MESSAGE).doesNotContain("falha fictícia");
        assertThat(world.optOuts.writes.get()).as("uma tentativa, sem repetição").isEqualTo(1);
        assertThat(world.optOuts.records).isEmpty();
        assertThat(world.sender.calls.get()).isZero();
    }

    // ---------- depois da revogação, nenhum envio ----------

    @Test
    void afterRevokingNoMessageGoesOutForTheSameOrder() throws Exception {
        world.put(CODE, OrderStatus.READY, PHONE);
        assertThat(perform(post(optOut(CODE)), UserRole.KITCHEN).getResponse().getStatus()).isEqualTo(204);

        MvcResult send = perform(post(ready(CODE)), UserRole.KITCHEN);

        assertRevokedRefusal(send);
        assertThat(world.sender.calls.get()).isZero();
        assertThat(world.store.claims).isEmpty();
    }

    @Test
    void revokingOnADeliveredOrderBlocksAnotherOrderWithTheSamePhoneEvenWithOtherFormatting() throws Exception {
        world.put(CODE, OrderStatus.DELIVERED, PHONE);
        world.put(OTHER_CODE, OrderStatus.READY, SAME_PHONE_FORMATTED);
        assertThat(perform(post(optOut(CODE)), UserRole.KITCHEN).getResponse().getStatus()).isEqualTo(204);

        MvcResult send = perform(post(ready(OTHER_CODE)), UserRole.OWNER);

        assertRevokedRefusal(send);
        assertThat(world.sender.calls.get()).isZero();
        assertThat(world.store.claims).isEmpty();
    }

    @Test
    void aMessageAlreadySentStaysAsTheOnlyOneEvenWhenTheResendIsConfirmed() throws Exception {
        world.put(CODE, OrderStatus.READY, PHONE);
        assertThat(perform(post(ready(CODE)), UserRole.KITCHEN).getResponse().getStatus()).isEqualTo(204);
        assertThat(world.sender.calls.get()).isEqualTo(1);

        assertThat(perform(post(optOut(CODE)), UserRole.KITCHEN).getResponse().getStatus()).isEqualTo(204);
        MvcResult plain = perform(post(ready(CODE)), UserRole.KITCHEN);
        MvcResult confirmed = perform(post(ready(CODE)).param("confirmResend", "true"), UserRole.OWNER);

        assertRevokedRefusal(plain);
        assertRevokedRefusal(confirmed);
        assertThat(world.sender.calls.get()).as("nenhum envio depois da revogação").isEqualTo(1);
        assertThat(world.store.claims).hasSize(1);
        assertThat(world.store.record.getState()).isEqualTo(ReadyNotificationState.ACCEPTED);
    }

    @Test
    void anotherPhoneIsNotAffected() throws Exception {
        world.put(CODE, OrderStatus.DELIVERED, PHONE);
        world.put(OTHER_CODE, OrderStatus.READY, "11987654321");
        assertThat(perform(post(optOut(CODE)), UserRole.KITCHEN).getResponse().getStatus()).isEqualTo(204);

        assertThat(perform(post(ready(OTHER_CODE)), UserRole.KITCHEN).getResponse().getStatus()).isEqualTo(204);
        assertThat(world.sender.calls.get()).isEqualTo(1);
    }

    // ---------- autorização ----------

    @Test
    void withoutATokenBothEndpointsAnswer401AndNothingHappens() throws Exception {
        world.put(CODE, OrderStatus.READY, PHONE);

        assertThat(mockMvc.perform(post(optOut(CODE))).andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(mockMvc.perform(post(ready(CODE))).andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(mockMvc.perform(post(optOut(CODE)).header("Authorization", "Bearer token.adulterado.x"))
                .andReturn().getResponse().getStatus()).isEqualTo(401);

        assertNothingHappened();
    }

    @Test
    void aValidTokenWithAnotherRoleAnswers403AndNothingHappens() throws Exception {
        world.put(CODE, OrderStatus.DELIVERED, PHONE);

        for (String role : new String[]{"CUSTOMER", "ADMIN"}) {
            assertThat(mockMvc.perform(post(optOut(CODE)).header("Authorization", rawRole(role))).andReturn()
                    .getResponse().getStatus()).as(role).isEqualTo(403);
            assertThat(mockMvc.perform(post(ready(CODE)).header("Authorization", rawRole(role))).andReturn()
                    .getResponse().getStatus()).as(role).isEqualTo(403);
        }

        assertNothingHappened();
    }

    // ---------- apoio ----------

    private void assertNothingHappened() {
        assertThat(world.repositoryCalls).isEmpty();
        assertThat(world.optOuts.writes.get()).isZero();
        assertThat(world.sender.calls.get()).isZero();
        assertThat(world.store.claims).isEmpty();
    }

    private static void assertRevokedRefusal(MvcResult result) throws Exception {
        assertThat(result.getResponse().getStatus()).isEqualTo(422);
        assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .contains("pediu para não receber avisos por WhatsApp");
    }

    private MvcResult perform(MockHttpServletRequestBuilder request, UserRole role) throws Exception {
        return mockMvc.perform(request.header("Authorization",
                "Bearer " + jwtService.generateToken("teste@exemplo.com", role))).andReturn();
    }

    /** Token assinado com a chave de teste, mas com um papel que não existe no domínio (só KITCHEN e OWNER). */
    private String rawRole(String role) {
        SecretKey key = Keys.hmacShaKeyFor(jwtSecret.getBytes(StandardCharsets.UTF_8));
        Instant now = Instant.now();
        return "Bearer " + Jwts.builder().subject("teste@exemplo.com").claim("role", role).issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(3600))).signWith(key).compact();
    }

    private static String optOut(String code) {
        return "/api/v1/orders/" + code + "/whatsapp-opt-out";
    }

    private static String ready(String code) {
        return "/api/v1/orders/" + code + "/whatsapp-ready-message";
    }

    private static String fingerprint(Order order) {
        return String.join("|", String.valueOf(order.getStatus()), String.valueOf(order.getTotalPrice()),
                String.valueOf(order.getPaymentMethod()), String.valueOf(order.getPaymentMode()),
                String.valueOf(order.getPhoneNumber()), String.valueOf(order.getUpdatedAt()),
                String.valueOf(order.getConfirmedAt()), String.valueOf(order.getWhatsappConsent()));
    }

    // ---------- dublês (banco e provedor em memória) ----------

    static final class World {
        static final Instant NOW = Instant.parse("2026-11-09T12:00:00Z");

        final Map<String, Order> orders = new ConcurrentHashMap<>();
        final List<String> repositoryCalls = new ArrayList<>();
        final Store store = new Store();
        final OptOuts optOuts = new OptOuts();
        final Sender sender = new Sender();

        synchronized void reset() {
            orders.clear();
            repositoryCalls.clear();
            store.reset();
            optOuts.reset();
            sender.reset();
        }

        Order put(String code, OrderStatus status, String phone) {
            WhatsAppConsent consent = new WhatsAppConsent(Instant.parse("2026-11-09T11:00:00Z"),
                    WhatsAppConsent.SOURCE_CUSTOMER_APP, WhatsAppConsent.TEXT_VERSION_V1);
            Order order = Order.builder().id("id-" + code).orderCode(code).status(status).phoneNumber(phone)
                    .customerName("Maria Silva").orderType(OrderType.TAKEAWAY).whatsappConsent(consent)
                    .totalPrice(new BigDecimal("42.90")).paymentMethod(PaymentMethod.PIX).paymentMode(PaymentMode.ONLINE)
                    .updatedAt(Instant.parse("2026-11-09T11:30:00Z")).confirmedAt(Instant.parse("2026-11-09T10:05:00Z"))
                    .createdAt(Instant.parse("2026-11-09T10:00:00Z")).build();
            orders.put(code, order);
            return order;
        }

        OrderRepository repository() {
            return (OrderRepository) Proxy.newProxyInstance(OrderRepository.class.getClassLoader(),
                    new Class<?>[]{OrderRepository.class}, (proxy, method, args) -> {
                        synchronized (this) {
                            repositoryCalls.add(method.getName());
                        }
                        if (method.getName().equals("findByOrderCode")) {
                            return Optional.ofNullable(orders.get((String) args[0]));
                        }
                        throw new UnsupportedOperationException(method.getName());
                    });
        }
    }

    static final class Sender implements WhatsAppMessageSender {
        final AtomicInteger calls = new AtomicInteger();

        void reset() {
            calls.set(0);
        }

        @Override
        public String sendOrderReady(String phoneNumber, String customerName, String orderCode) {
            return "wamid.FICTICIO" + calls.incrementAndGet();
        }
    }

    /** Imita o upsert com setOnInsert do MongoWhatsAppOptOutStore: o primeiro registro de cada telefone vence. */
    static final class OptOuts implements WhatsAppOptOutStore {
        final List<Object[]> records = new ArrayList<>();
        final AtomicInteger writes = new AtomicInteger();
        volatile RuntimeException failure;

        synchronized void reset() {
            records.clear();
            writes.set(0);
            failure = null;
        }

        @Override
        public synchronized boolean isOptedOut(String phoneKey) {
            return records.stream().anyMatch(record -> record[0].equals(phoneKey));
        }

        @Override
        public synchronized void optOut(String phoneKey, Instant at, WhatsAppOptOutSource source, String recordedBy,
                                        String orderCode) {
            writes.incrementAndGet();
            if (failure != null) {
                throw failure;
            }
            if (!isOptedOut(phoneKey)) {
                records.add(new Object[]{phoneKey, source, recordedBy, orderCode});
            }
        }
    }

    static final class Store implements ReadyNotificationStore {
        final List<String> claims = new ArrayList<>();
        volatile ReadyNotification record;

        synchronized void reset() {
            claims.clear();
            record = null;
        }

        @Override
        public synchronized Optional<ReadyNotification> find(String orderCode) {
            return Optional.ofNullable(record != null && record.getOrderCode().equals(orderCode) ? record : null);
        }

        @Override
        public synchronized boolean claim(String orderCode, String claimId, Instant now, Duration lease,
                                          boolean resendConfirmed, String confirmedBy) {
            ReadyNotification current = find(orderCode).orElse(null);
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
            record = new ReadyNotification(orderCode, state, claimId, record.getClaimedAt(), now, providerMessageId,
                    failureCode, record.getAttempts(), null, null);
            return true;
        }
    }
}
