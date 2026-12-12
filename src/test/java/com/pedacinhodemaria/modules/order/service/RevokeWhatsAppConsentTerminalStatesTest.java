package com.pedacinhodemaria.modules.order.service;

import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.domain.OrderType;
import com.pedacinhodemaria.modules.order.domain.PaymentMethod;
import com.pedacinhodemaria.modules.order.domain.PaymentMode;
import com.pedacinhodemaria.modules.order.domain.WhatsAppOptOutSource;
import com.pedacinhodemaria.modules.order.repository.OrderRepository;
import com.pedacinhodemaria.shared.exception.PhoneNumberNotAvailableException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.Constructor;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Revogação pela equipe em TODOS os estados do pedido (OrderStatus inteiro, inclusive os terminais DELIVERED e
 * CANCELLED e o PENDING_PAYMENT): a regra atual não depende do estado, só lê o pedido e grava o opt-out do telefone.
 * O pedido e os dados financeiros não mudam. Valores fictícios.
 *
 * A idempotência aqui é a do dublê, que imita o upsert com setOnInsert da implementação Mongo (o primeiro registro
 * vence). A prova real no MongoDB fica com os testes de integração que rodam no CI.
 */
class RevokeWhatsAppConsentTerminalStatesTest {

    private static final Instant NOW = Instant.parse("2026-11-09T12:00:00Z");
    private static final String CODE = "PM-K7R2M9QX";
    private static final String PHONE = "21999998888";
    private static final String PHONE_KEY = "2199998888";
    private static final BigDecimal TOTAL = new BigDecimal("42.90");
    private static final Instant CREATED = Instant.parse("2026-11-09T10:00:00Z");
    private static final Instant UPDATED = Instant.parse("2026-11-09T11:30:00Z");
    private static final Instant CONFIRMED = Instant.parse("2026-11-09T10:05:00Z");

    private final Map<String, Order> orders = new LinkedHashMap<>();
    private final List<String> repositoryCalls = new ArrayList<>();
    private final FirstWriteWinsOptOutStore optOuts = new FirstWriteWinsOptOutStore();
    private RevokeWhatsAppConsentUseCase useCase;

    @BeforeEach
    void setUp() {
        OrderRepository repository = (OrderRepository) Proxy.newProxyInstance(OrderRepository.class.getClassLoader(),
                new Class<?>[]{OrderRepository.class}, (proxy, method, args) -> {
                    repositoryCalls.add(method.getName());
                    if (method.getName().equals("findByOrderCode")) {
                        return Optional.ofNullable(orders.get((String) args[0]));
                    }
                    throw new UnsupportedOperationException("a revogação não pode chamar " + method.getName());
                });
        useCase = new RevokeWhatsAppConsentUseCase(repository, optOuts, new PhoneNumberNormalizer(),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @ParameterizedTest
    @EnumSource(OrderStatus.class)
    void theStaffCanRevokeInEveryOrderStatusWithoutChangingTheOrderOrItsPayment(OrderStatus status) {
        Order order = order(CODE, status, PHONE);
        Snapshot before = Snapshot.of(order);

        useCase.execute(CODE, "ana@restaurante.com");

        assertThat(optOuts.isOptedOut(PHONE_KEY)).isTrue();
        assertThat(optOuts.records).singleElement().satisfies(record -> {
            assertThat(record.phoneKey()).isEqualTo(PHONE_KEY);
            assertThat(record.at()).isEqualTo(NOW);
            assertThat(record.source()).isEqualTo(WhatsAppOptOutSource.STAFF);
            assertThat(record.recordedBy()).isEqualTo("ana@restaurante.com");
            assertThat(record.orderCode()).isEqualTo(CODE);
        });
        assertThat(Snapshot.of(order)).as("estado do pedido e dados financeiros intactos").isEqualTo(before);
        assertThat(repositoryCalls).as("só leitura do pedido, nenhuma gravação").containsOnly("findByOrderCode");
    }

    @Test
    void theRuleCoversEveryStateOfTheDomainSoANewStateCannotBeForgotten() {
        assertThat(OrderStatus.values()).containsExactlyInAnyOrder(OrderStatus.PENDING_PAYMENT, OrderStatus.RECEIVED,
                OrderStatus.PREPARING, OrderStatus.READY, OrderStatus.DELIVERED, OrderStatus.CANCELLED);
    }

    @Test
    void repeatingTheRevocationIsIdempotentAndKeepsTheFirstRecord() {
        order(CODE, OrderStatus.DELIVERED, PHONE);
        order("PM-OUTRO0001", OrderStatus.CANCELLED, "(21) 99999-8888");

        useCase.execute(CODE, "ana@restaurante.com");
        useCase.execute(CODE, "bia@restaurante.com");
        useCase.execute("PM-OUTRO0001", "caio@restaurante.com");

        assertThat(optOuts.writes).as("cada pedido de revogação chega ao store").isEqualTo(3);
        assertThat(optOuts.records).as("um único registro por telefone, mesmo com formatação diferente").singleElement()
                .satisfies(record -> {
                    assertThat(record.recordedBy()).isEqualTo("ana@restaurante.com");
                    assertThat(record.orderCode()).isEqualTo(CODE);
                });
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"123", "   ", "abc", "219999988881234"})
    void anOrderWithoutAUsablePhoneIsRefusedInAnyStateAndNothingIsRecorded(String phone) {
        for (OrderStatus status : OrderStatus.values()) {
            String code = "PM-" + status.name();
            order(code, status, phone);

            assertThatThrownBy(() -> useCase.execute(code, "ana@restaurante.com"))
                    .isInstanceOf(PhoneNumberNotAvailableException.class);
        }
        assertThat(optOuts.writes).isZero();
        assertThat(optOuts.records).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(value = OrderStatus.class, names = {"DELIVERED", "CANCELLED"})
    void aFailedWriteIsPropagatedOnceRecordsNothingAndLeavesTheOrderUntouched(OrderStatus status) {
        Order order = order(CODE, status, PHONE);
        Snapshot before = Snapshot.of(order);
        IllegalStateException failure = new IllegalStateException("falha fictícia de gravação");
        optOuts.failure = failure;

        assertThatThrownBy(() -> useCase.execute(CODE, "ana@restaurante.com")).isSameAs(failure);

        assertThat(optOuts.writes).as("uma tentativa, sem repetição automática").isEqualTo(1);
        assertThat(optOuts.records).isEmpty();
        assertThat(Snapshot.of(order)).isEqualTo(before);
        assertThat(repositoryCalls).containsOnly("findByOrderCode");
    }

    @Test
    void theRevocationDoesNotDependOnAnyPaymentComponent() {
        for (Constructor<?> constructor : RevokeWhatsAppConsentUseCase.class.getConstructors()) {
            assertThat(Arrays.stream(constructor.getParameterTypes()).map(Class::getName))
                    .noneMatch(name -> name.contains(".payment."));
        }
    }

    // ---------- apoio ----------

    private Order order(String code, OrderStatus status, String phone) {
        Order order = Order.builder().id("id-" + code).orderCode(code).status(status).phoneNumber(phone)
                .customerName("Maria Silva").orderType(OrderType.TAKEAWAY).mealName("Prato fictício")
                .mealPrice(new BigDecimal("39.90")).totalPrice(TOTAL).paymentMethod(PaymentMethod.PIX)
                .paymentMode(PaymentMode.ONLINE).pickupTime(LocalTime.of(12, 30)).createdAt(CREATED)
                .updatedAt(UPDATED).confirmedAt(CONFIRMED).build();
        orders.put(code, order);
        return order;
    }

    private record Snapshot(String id, String orderCode, OrderStatus status, String phoneNumber, BigDecimal mealPrice,
                            BigDecimal totalPrice, PaymentMethod paymentMethod, PaymentMode paymentMode,
                            Instant createdAt, Instant updatedAt, Instant confirmedAt, Object whatsappConsent) {
        static Snapshot of(Order order) {
            return new Snapshot(order.getId(), order.getOrderCode(), order.getStatus(), order.getPhoneNumber(),
                    order.getMealPrice(), order.getTotalPrice(), order.getPaymentMethod(), order.getPaymentMode(),
                    order.getCreatedAt(), order.getUpdatedAt(), order.getConfirmedAt(), order.getWhatsappConsent());
        }
    }

    private record OptOutRecord(String phoneKey, Instant at, WhatsAppOptOutSource source, String recordedBy,
                                String orderCode) {
    }

    /** Imita o upsert com setOnInsert do MongoWhatsAppOptOutStore: o primeiro registro de cada telefone vence. */
    private static final class FirstWriteWinsOptOutStore implements WhatsAppOptOutStore {
        final List<OptOutRecord> records = new ArrayList<>();
        int writes;
        RuntimeException failure;

        @Override
        public boolean isOptedOut(String phoneKey) {
            return records.stream().anyMatch(record -> record.phoneKey().equals(phoneKey));
        }

        @Override
        public void optOut(String phoneKey, Instant at, WhatsAppOptOutSource source, String recordedBy, String orderCode) {
            writes++;
            if (failure != null) {
                throw failure;
            }
            if (!isOptedOut(phoneKey)) {
                records.add(new OptOutRecord(phoneKey, at, source, recordedBy, orderCode));
            }
        }
    }
}
