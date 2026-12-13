package com.pedacinhodemaria.modules.order.service;

import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.domain.WhatsAppOptOutSource;
import com.pedacinhodemaria.modules.order.repository.OrderRepository;
import com.pedacinhodemaria.shared.exception.OrderNotFoundException;
import com.pedacinhodemaria.shared.exception.PhoneNumberNotAvailableException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RevokeWhatsAppConsentUseCaseTest {

    private static final Instant NOW = Instant.parse("2026-11-09T12:00:00Z");

    private final Map<String, Order> orders = new HashMap<>();
    private final List<Object[]> recorded = new ArrayList<>();
    private RevokeWhatsAppConsentUseCase useCase;

    @BeforeEach
    void setUp() {
        OrderRepository repository = (OrderRepository) Proxy.newProxyInstance(
                OrderRepository.class.getClassLoader(), new Class<?>[]{OrderRepository.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("findByOrderCode")) {
                        return Optional.ofNullable(orders.get((String) args[0]));
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
        WhatsAppOptOutStore store = new WhatsAppOptOutStore() {
            @Override
            public boolean isOptedOut(String phoneKey) {
                return false;
            }

            @Override
            public void optOut(String phoneKey, Instant at, WhatsAppOptOutSource source, String recordedBy, String orderCode) {
                recorded.add(new Object[]{phoneKey, at, source, recordedBy, orderCode});
            }
        };
        useCase = new RevokeWhatsAppConsentUseCase(repository, store, new PhoneNumberNormalizer(), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private void order(String code, String phone) {
        orders.put(code, Order.builder().orderCode(code).status(OrderStatus.READY).phoneNumber(phone).build());
    }

    @Test
    void theRevocationIsRecordedForTheOrdersPhoneWithWhoRecordedItAndWhen() {
        order("PM-1", "21999998888");

        useCase.execute("PM-1", "ana@restaurante.com");

        assertThat(recorded).hasSize(1);
        Object[] entry = recorded.get(0);
        assertThat(entry[0]).isEqualTo("2199998888");
        assertThat(entry[1]).isEqualTo(NOW);
        assertThat(entry[2]).isEqualTo(WhatsAppOptOutSource.STAFF);
        assertThat(entry[3]).isEqualTo("ana@restaurante.com");
        assertThat(entry[4]).isEqualTo("PM-1");
    }

    @Test
    void anUnknownOrderIsNotFound() {
        assertThatThrownBy(() -> useCase.execute("PM-NAO", "ana")).isInstanceOf(OrderNotFoundException.class);
        assertThat(recorded).isEmpty();
    }

    @Test
    void anOrderWithoutAUsablePhoneCannotBeRevoked() {
        order("PM-2", null);
        order("PM-3", "123");

        assertThatThrownBy(() -> useCase.execute("PM-2", "ana")).isInstanceOf(PhoneNumberNotAvailableException.class);
        assertThatThrownBy(() -> useCase.execute("PM-3", "ana")).isInstanceOf(PhoneNumberNotAvailableException.class);
        assertThat(recorded).isEmpty();
    }
}
