package com.pedacinhodemaria.modules.order.service;

import com.pedacinhodemaria.modules.menu.domain.Meal;
import com.pedacinhodemaria.modules.menu.domain.MealType;
import com.pedacinhodemaria.modules.menu.service.DrinkService;
import com.pedacinhodemaria.modules.menu.service.ExtraService;
import com.pedacinhodemaria.modules.menu.service.MenuService;
import com.pedacinhodemaria.modules.menu.service.SideDishService;
import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.OrderType;
import com.pedacinhodemaria.modules.order.domain.PaymentMethod;
import com.pedacinhodemaria.modules.order.domain.WhatsAppConsent;
import com.pedacinhodemaria.modules.order.dto.CreateOrderRequest;
import com.pedacinhodemaria.modules.order.dto.OrderResponse;
import com.pedacinhodemaria.modules.order.mapper.OrderMapper;
import com.pedacinhodemaria.modules.order.repository.OrderRepository;
import com.pedacinhodemaria.modules.order.websocket.OrderEventPublisher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * O consentimento para o aviso por WhatsApp é decidido no servidor, na criação do pedido: só um "sim" explícito
 * (true, versão de texto conhecida, pedido para viagem com telefone) é gravado; qualquer outra coisa deixa o
 * pedido sem consentimento, e o pedido é criado do mesmo jeito.
 */
@ExtendWith(MockitoExtension.class)
class CreateOrderUseCaseConsentTest {

    private static final String PHONE_INPUT = "(21) 99999-8888";

    @Mock private MenuService menuService;
    @Mock private SideDishService sideDishService;
    @Mock private ExtraService extraService;
    @Mock private DrinkService drinkService;
    @Mock private OrderRepository orderRepository;
    @Mock private OrderMapper orderMapper;
    @Mock private OrderEventPublisher eventPublisher;
    @Mock private OrderCodeGenerator codeGenerator;
    @Mock private PhoneNumberNormalizer phoneNumberNormalizer;

    private CreateOrderUseCase useCase;

    @BeforeEach
    void setUp() {
        Clock fixedClock = new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneId.of("UTC");
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return Instant.parse("2024-01-01T10:30:00Z");
            }
        };
        useCase = new CreateOrderUseCase(menuService, sideDishService, extraService, drinkService, orderRepository,
                orderMapper, eventPublisher, codeGenerator, new PickupTimePolicy(fixedClock), phoneNumberNormalizer, () -> true);

        Meal meal = Meal.builder()
                .id("meal-1").name("Feijoada").price(new BigDecimal("28.90")).estimatedPrepTimeMinutes(30)
                .type(MealType.FIXED).active(true).requiresSideDish(false).build();
        when(menuService.getActiveMealOrThrow("meal-1")).thenReturn(meal);
        when(orderRepository.findByOrderCode(anyString())).thenReturn(Optional.empty());
        when(codeGenerator.generate()).thenReturn("PM-AAAA0001");
        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));
        when(orderMapper.toResponse(any(Order.class))).thenReturn(mock(OrderResponse.class));
    }

    private Order created(OrderType type, String phone, Boolean optIn, String version) {
        if (type == OrderType.TAKEAWAY) {
            when(phoneNumberNormalizer.normalizeAndValidate(PHONE_INPUT, true)).thenReturn("21999998888");
        }
        CreateOrderRequest request = new CreateOrderRequest("Maria Silva", "meal-1", null, null, null, LocalTime.of(12, 30),
                type, type == OrderType.TAKEAWAY ? Boolean.TRUE : null, PaymentMethod.PIX, null, phone, null, optIn, version);

        useCase.execute(request);

        ArgumentCaptor<Order> saved = ArgumentCaptor.forClass(Order.class);
        verify(orderRepository).save(saved.capture());
        return saved.getValue();
    }

    @Test
    void anExplicitYesOnATakeawayOrderIsRecordedWithServerSideEvidence() {
        Order order = created(OrderType.TAKEAWAY, PHONE_INPUT, true, "v1");

        WhatsAppConsent consent = order.getWhatsappConsent();
        assertThat(consent).isNotNull();
        assertThat(consent.getSource()).isEqualTo(WhatsAppConsent.SOURCE_CUSTOMER_APP);
        assertThat(consent.getTextVersion()).isEqualTo("v1");
        assertThat(consent.getGrantedAt()).as("o instante vem do servidor").isNotNull();
        assertThat(order.getPhoneNumber()).isEqualTo("21999998888");
    }

    @Test
    void anUntickedCheckboxMeansNoConsentAndTheOrderIsStillCreated() {
        assertThat(created(OrderType.TAKEAWAY, PHONE_INPUT, false, "v1").getWhatsappConsent()).isNull();
    }

    @Test
    void anAbsentValueMeansNoConsent() {
        assertThat(created(OrderType.TAKEAWAY, PHONE_INPUT, null, null).getWhatsappConsent()).isNull();
    }

    @Test
    void aYesWithAnUnknownTextVersionIsNotConsent() {
        assertThat(created(OrderType.TAKEAWAY, PHONE_INPUT, true, "v99").getWhatsappConsent()).isNull();
    }

    @Test
    void aYesOnADineInOrderIsNotConsentBecauseThereIsNoPhone() {
        Order order = created(OrderType.DINE_IN, null, true, "v1");

        assertThat(order.getWhatsappConsent()).isNull();
        assertThat(order.getPhoneNumber()).isNull();
    }

    @Test
    void legacyClientsThatSendNoConsentFieldsCreateOrdersWithoutConsent() {
        CreateOrderRequest legacy = new CreateOrderRequest("Maria Silva", "meal-1", null, null, null, LocalTime.of(12, 30),
                OrderType.DINE_IN, null, PaymentMethod.PIX, null, null);

        useCase.execute(legacy);

        ArgumentCaptor<Order> saved = ArgumentCaptor.forClass(Order.class);
        verify(orderRepository).save(saved.capture());
        assertThat(saved.getValue().getWhatsappConsent()).isNull();
        assertThat(legacy.whatsappOptIn()).isNull();
        assertThat(legacy.whatsappConsentTextVersion()).isNull();
    }

    @Test
    void theConsentDecisionNeverChangesPriceOrPaymentFields() {
        Order consenting = created(OrderType.TAKEAWAY, PHONE_INPUT, true, "v1");

        org.mockito.Mockito.reset(orderRepository);
        when(orderRepository.findByOrderCode(anyString())).thenReturn(Optional.empty());
        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));
        when(phoneNumberNormalizer.normalizeAndValidate(PHONE_INPUT, true)).thenReturn("21999998888");
        CreateOrderRequest declining = new CreateOrderRequest("Maria Silva", "meal-1", null, null, null, LocalTime.of(12, 30),
                OrderType.TAKEAWAY, Boolean.TRUE, PaymentMethod.PIX, null, PHONE_INPUT, null, false, null);
        useCase.execute(declining);
        ArgumentCaptor<Order> saved = ArgumentCaptor.forClass(Order.class);
        verify(orderRepository).save(saved.capture());
        Order refusing = saved.getValue();

        assertThat(refusing.getTotalPrice()).isEqualByComparingTo(consenting.getTotalPrice());
        assertThat(refusing.getPaymentMethod()).isEqualTo(consenting.getPaymentMethod());
        assertThat(refusing.getPaymentMode()).isEqualTo(consenting.getPaymentMode());
        assertThat(refusing.getStatus()).isEqualTo(consenting.getStatus());
        assertThat(refusing.getPhoneNumber()).isEqualTo(consenting.getPhoneNumber());
    }
}
