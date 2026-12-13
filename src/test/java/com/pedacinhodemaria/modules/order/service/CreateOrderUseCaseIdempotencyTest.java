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
import com.pedacinhodemaria.modules.order.domain.PaymentMode;
import com.pedacinhodemaria.modules.order.dto.CreateOrderRequest;
import com.pedacinhodemaria.modules.order.dto.OrderResponse;
import com.pedacinhodemaria.modules.order.mapper.OrderMapper;
import com.pedacinhodemaria.modules.order.repository.OrderRepository;
import com.pedacinhodemaria.modules.order.websocket.OrderEventPublisher;
import com.pedacinhodemaria.shared.exception.OrderIdempotencyException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Criação idempotente do pedido: a mesma tentativa (mesma chave e mesmo conteúdo) nunca vira dois pedidos nem dois
 * avisos à cozinha. Aqui o repositório é simulado; a garantia do índice único contra duas gravações simultâneas é
 * provada no banco real por OrderIdempotencyMongoIntegrationTest (CI).
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CreateOrderUseCaseIdempotencyTest {

    private static final String KEY = "5f0c2a52-9a41-4c6e-8f2b-3d1e7a9b0c11";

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
        PickupTimePolicy policy = new PickupTimePolicy(Clock.fixed(Instant.parse("2024-01-01T10:30:00Z"), ZoneId.of("UTC")));
        useCase = new CreateOrderUseCase(menuService, sideDishService, extraService, drinkService, orderRepository,
                orderMapper, eventPublisher, codeGenerator, policy, phoneNumberNormalizer, () -> true);
        Meal meal = Meal.builder().id("meal-1").name("Feijoada").price(new BigDecimal("28.90"))
                .estimatedPrepTimeMinutes(30).type(MealType.FIXED).active(true).requiresSideDish(false).build();
        when(menuService.getActiveMealOrThrow("meal-1")).thenReturn(meal);
        when(codeGenerator.generate()).thenReturn("PM-ABCDE");
        when(orderRepository.findByOrderCode(any())).thenReturn(Optional.empty());
        when(orderRepository.findByIdempotencyKey(any())).thenReturn(Optional.empty());
        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));
        when(orderMapper.toResponse(any(Order.class))).thenReturn(mock(OrderResponse.class));
    }

    private CreateOrderRequest request(String customerName, PaymentMode mode) {
        return new CreateOrderRequest(customerName, "meal-1", null, null, null, LocalTime.of(12, 30),
                OrderType.DINE_IN, null, PaymentMethod.PIX, null, null, mode);
    }

    private Order savedOrder() {
        ArgumentCaptor<Order> captor = ArgumentCaptor.forClass(Order.class);
        verify(orderRepository).save(captor.capture());
        return captor.getValue();
    }

    @Test
    void theFirstAttemptStoresTheKeyAndOnlyADigestOfTheContent() {
        useCase.execute(request("Maria Silva", PaymentMode.AT_COUNTER), KEY);

        Order saved = savedOrder();
        assertThat(saved.getIdempotencyKey()).isEqualTo(KEY);
        assertThat(saved.getIdempotencyFingerprint()).matches("[0-9a-f]{64}").doesNotContain("Maria");
        verify(eventPublisher, times(1)).publishOrderCreated(any());
    }

    @Test
    void repeatingTheSameAttemptReturnsTheSameOrderWithoutSavingOrNotifyingTheKitchenAgain() {
        useCase.execute(request("Maria Silva", PaymentMode.AT_COUNTER), KEY);
        Order first = savedOrder();
        when(orderRepository.findByIdempotencyKey(KEY)).thenReturn(Optional.of(first));

        useCase.execute(request("Maria Silva", PaymentMode.AT_COUNTER), KEY);
        useCase.execute(request("Maria Silva", PaymentMode.AT_COUNTER), KEY);

        verify(orderRepository, times(1)).save(any(Order.class));
        verify(eventPublisher, times(1)).publishOrderCreated(any());
        verify(codeGenerator, times(1)).generate();
        verify(orderMapper, times(3)).toResponse(first);
    }

    @Test
    void theSameKeyWithAnotherContentIsRefusedAndCreatesNothing() {
        useCase.execute(request("Maria Silva", PaymentMode.AT_COUNTER), KEY);
        Order first = savedOrder();
        when(orderRepository.findByIdempotencyKey(KEY)).thenReturn(Optional.of(first));

        assertThatThrownBy(() -> useCase.execute(request("Outra Pessoa", PaymentMode.AT_COUNTER), KEY))
                .isInstanceOfSatisfying(OrderIdempotencyException.class, ex -> {
                    assertThat(ex.getHttpStatus()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(ex.getMessage()).doesNotContain(KEY);
                });

        verify(orderRepository, times(1)).save(any(Order.class));
        verify(eventPublisher, times(1)).publishOrderCreated(any());
    }

    /** Duas requisições simultâneas: o índice único recusa a segunda gravação; ela devolve o pedido da primeira. */
    @Test
    void theRequestThatLosesTheRaceReturnsTheWinnersOrderAndNotifiesNobody() {
        Order winner = Order.builder().orderCode("PM-WINNER").idempotencyKey(KEY).paymentMode(PaymentMode.AT_COUNTER).build();
        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> {
            Order losing = inv.getArgument(0);
            winner.setIdempotencyFingerprint(losing.getIdempotencyFingerprint());
            when(orderRepository.findByIdempotencyKey(KEY)).thenReturn(Optional.of(winner));
            throw new DuplicateKeyException("E11000 idempotency_key_unique");
        });

        useCase.execute(request("Maria Silva", PaymentMode.AT_COUNTER), KEY);

        verify(orderRepository, times(1)).save(any(Order.class));
        verify(orderMapper).toResponse(winner);
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void anOrderCodeCollisionWithAKeyStillGetsANewCodeAndIsSaved() {
        when(codeGenerator.generate()).thenReturn("PM-ABCDE", "PM-FGHIJ");
        when(orderRepository.save(any(Order.class)))
                .thenThrow(new DuplicateKeyException("E11000 order_code_unique"))
                .thenAnswer(inv -> inv.getArgument(0));

        useCase.execute(request("Maria Silva", PaymentMode.AT_COUNTER), KEY);

        ArgumentCaptor<Order> captor = ArgumentCaptor.forClass(Order.class);
        verify(orderRepository, times(2)).save(captor.capture());
        assertThat(captor.getValue().getOrderCode()).isEqualTo("PM-FGHIJ");
        verify(eventPublisher, times(1)).publishOrderCreated(any());
    }

    @Test
    void differentAttemptsCreateDifferentOrders() {
        useCase.execute(request("Maria Silva", PaymentMode.AT_COUNTER), KEY);
        useCase.execute(request("Maria Silva", PaymentMode.AT_COUNTER), "outra-tentativa-0123456789");

        verify(orderRepository, times(2)).save(any(Order.class));
        verify(eventPublisher, times(2)).publishOrderCreated(any());
    }

    @Test
    void withoutAKeyNothingIsLookedUpAndNoKeyIsStored() {
        useCase.execute(request("Maria Silva", PaymentMode.AT_COUNTER));

        Order saved = savedOrder();
        assertThat(saved.getIdempotencyKey()).isNull();
        assertThat(saved.getIdempotencyFingerprint()).isNull();
        verify(orderRepository, never()).findByIdempotencyKey(any());
    }

    @Test
    void aReplayedOnlineOrderIsNeverPublishedToTheKitchen() {
        useCase.execute(request("Maria Silva", PaymentMode.ONLINE), KEY);
        Order first = savedOrder();
        when(orderRepository.findByIdempotencyKey(KEY)).thenReturn(Optional.of(first));

        useCase.execute(request("Maria Silva", PaymentMode.ONLINE), KEY);

        verifyNoInteractions(eventPublisher);
        verify(orderRepository, times(1)).save(any(Order.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "curta", "com espaço dentro da chave", "chave\r\ncom-quebra-de-linha-0001",
            "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", "{\"$ne\":null}-0123456789"})
    void aMalformedKeyIsRefusedBeforeTouchingTheDatabase(String badKey) {
        assertThatThrownBy(() -> useCase.execute(request("Maria Silva", PaymentMode.AT_COUNTER), badKey))
                .isInstanceOfSatisfying(OrderIdempotencyException.class,
                        ex -> assertThat(ex.getHttpStatus()).isEqualTo(HttpStatus.BAD_REQUEST));

        verify(orderRepository, never()).findByIdempotencyKey(any());
        verify(orderRepository, never()).save(any(Order.class));
    }
}
