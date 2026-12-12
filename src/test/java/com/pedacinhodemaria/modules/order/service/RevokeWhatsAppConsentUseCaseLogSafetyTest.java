package com.pedacinhodemaria.modules.order.service;

import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.domain.OrderType;
import com.pedacinhodemaria.modules.order.domain.WhatsAppOptOutSource;
import com.pedacinhodemaria.modules.order.repository.OrderRepository;
import com.pedacinhodemaria.testsupport.logging.LogCapture;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Revogação pela equipe: o log não revela telefone, chave de revogação ou código completo. Valores fictícios. */
class RevokeWhatsAppConsentUseCaseLogSafetyTest {

    private static final String CODE = "PM-K7R2M9QX";
    private static final String PHONE = "11987654321";
    private static final String HOSTILE_USER = "ana\r\nWHATSAPP_OPT_OUT_RECORDED order=FAKE\u001b[31m";
    private static final Instant NOW = Instant.parse("2026-11-09T12:00:00Z");

    private final Store store = new Store();
    private final RevokeWhatsAppConsentUseCase useCase = new RevokeWhatsAppConsentUseCase(repository(), store,
            new PhoneNumberNormalizer(), Clock.fixed(NOW, ZoneOffset.UTC));

    private static OrderRepository repository() {
        Order order = Order.builder().orderCode(CODE).status(OrderStatus.DELIVERED).phoneNumber(PHONE)
                .customerName("Maria Silva").orderType(OrderType.TAKEAWAY).build();
        return (OrderRepository) Proxy.newProxyInstance(OrderRepository.class.getClassLoader(),
                new Class<?>[]{OrderRepository.class}, (proxy, method, args) -> {
                    if (method.getName().equals("findByOrderCode")) {
                        return Optional.of(order);
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    private static void assertLogsAreSafe(LogCapture capture) {
        capture.assertNoneContain(CODE, PHONE, "55" + PHONE, WhatsAppPhoneKey.fromNational(PHONE), "Maria", "E11000",
                "cluster0", "\r", "\n", "\u001b");
        capture.assertNoThrowable();
    }

    @Test
    void aRecordedRevocationLogsTheMaskedOrderAndASanitizedStaffUserWhileTheRecordKeepsTheOriginals() {
        try (LogCapture capture = LogCapture.of(RevokeWhatsAppConsentUseCase.class)) {
            useCase.execute(CODE, HOSTILE_USER);

            assertThat(capture.messages()).singleElement().asString()
                    .isEqualTo("WHATSAPP_OPT_OUT_RECORDED order=PM-*****9QX source=STAFF "
                            + "recordedBy=ana??WHATSAPP_OPT_OUT_RECORDED_order=FAKE?[31m");
            assertLogsAreSafe(capture);
        }
        assertThat(store.calls).containsExactly(WhatsAppPhoneKey.fromNational(PHONE) + "|STAFF|" + HOSTILE_USER + "|" + CODE);
    }

    @Test
    void aFailedWriteIsRethrownUnchangedAndThisUseCaseLogsNothingAboutIt() {
        IllegalStateException failure = new IllegalStateException("E11000 dup key: { _id: \"" + PHONE + "\" } cluster0 " + CODE);
        store.failure = failure;
        try (LogCapture capture = LogCapture.of(RevokeWhatsAppConsentUseCase.class)) {
            assertThatThrownBy(() -> useCase.execute(CODE, "ana")).isSameAs(failure);

            assertThat(capture.events()).as("sem registro de revogação que não aconteceu").isEmpty();
        }
    }

    private static final class Store implements WhatsAppOptOutStore {
        final List<String> calls = new ArrayList<>();
        volatile RuntimeException failure;

        @Override
        public boolean isOptedOut(String phoneKey) {
            return false;
        }

        @Override
        public void optOut(String phoneKey, Instant at, WhatsAppOptOutSource source, String recordedBy, String orderCode) {
            if (failure != null) {
                throw failure;
            }
            calls.add(phoneKey + "|" + source + "|" + recordedBy + "|" + orderCode);
        }
    }
}
