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
import org.springframework.dao.DuplicateKeyException;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Colisão de orderCode entre a verificação e a gravação: o índice único rejeita a segunda gravação
 * e o pedido deve ser salvo com outro código, em vez de virar erro 500.
 */
@ExtendWith(MockitoExtension.class)
class CreateOrderUseCaseCodeCollisionTest {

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
    }

    private CreateOrderRequest request() {
        return new CreateOrderRequest("Maria Silva", "meal-1", null, null, null, LocalTime.of(12, 30),
                OrderType.DINE_IN, null, PaymentMethod.PIX, null, null);
    }

    @Test
    void aDuplicateKeyOnSaveIsRetriedWithAnotherCode() {
        when(codeGenerator.generate()).thenReturn("PM-AAAA0001", "PM-AAAA0002");
        when(orderRepository.save(any(Order.class)))
                .thenThrow(new DuplicateKeyException("order_code_unique"))
                .thenAnswer(inv -> inv.getArgument(0));
        when(orderMapper.toResponse(any(Order.class))).thenReturn(mock(OrderResponse.class));

        OrderResponse response = useCase.execute(request());

        assertThat(response).isNotNull();
        ArgumentCaptor<Order> saved = ArgumentCaptor.forClass(Order.class);
        verify(orderRepository, times(2)).save(saved.capture());
        assertThat(saved.getAllValues().get(1).getOrderCode()).isEqualTo("PM-AAAA0002");
        verify(eventPublisher).publishOrderCreated(any());
    }

    @Test
    void persistentCollisionsEndInAControlledFailureWithoutPublishing() {
        when(codeGenerator.generate()).thenReturn("PM-AAAA0001", "PM-AAAA0002", "PM-AAAA0003", "PM-AAAA0004", "PM-AAAA0005");
        when(orderRepository.save(any(Order.class))).thenThrow(new DuplicateKeyException("order_code_unique"));

        assertThatThrownBy(() -> useCase.execute(request()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("orderCode");

        verify(orderRepository, times(5)).save(any(Order.class));
        verify(eventPublisher, never()).publishOrderCreated(any());
    }
}
