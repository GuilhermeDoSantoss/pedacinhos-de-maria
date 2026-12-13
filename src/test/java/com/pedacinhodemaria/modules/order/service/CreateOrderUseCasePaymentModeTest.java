package com.pedacinhodemaria.modules.order.service;

import com.pedacinhodemaria.modules.menu.domain.Meal;
import com.pedacinhodemaria.modules.menu.domain.MealType;
import com.pedacinhodemaria.modules.menu.service.DrinkService;
import com.pedacinhodemaria.modules.menu.service.ExtraService;
import com.pedacinhodemaria.modules.menu.service.MenuService;
import com.pedacinhodemaria.modules.menu.service.SideDishService;
import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.domain.OrderType;
import com.pedacinhodemaria.modules.order.domain.PaymentMethod;
import com.pedacinhodemaria.modules.order.domain.PaymentMode;
import com.pedacinhodemaria.modules.order.dto.CreateOrderRequest;
import com.pedacinhodemaria.modules.order.dto.OrderResponse;
import com.pedacinhodemaria.modules.order.mapper.OrderMapper;
import com.pedacinhodemaria.modules.order.repository.OrderRepository;
import com.pedacinhodemaria.modules.order.websocket.OrderEventPublisher;
import com.pedacinhodemaria.shared.exception.InvalidPaymentModeException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CreateOrderUseCasePaymentModeTest {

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
    private boolean onlineAvailable = true;

    @BeforeEach
    void setUp() {
        PickupTimePolicy policy = new PickupTimePolicy(Clock.fixed(Instant.parse("2024-01-01T10:30:00Z"), ZoneId.of("UTC")));
        useCase = new CreateOrderUseCase(menuService, sideDishService, extraService, drinkService, orderRepository,
                orderMapper, eventPublisher, codeGenerator, policy, phoneNumberNormalizer, () -> onlineAvailable);
    }

    private void stubOrderPersistence() {
        Meal meal = Meal.builder().id("meal-1").name("Feijoada").price(new BigDecimal("28.90"))
                .estimatedPrepTimeMinutes(30).type(MealType.FIXED).active(true).requiresSideDish(false).build();
        when(menuService.getActiveMealOrThrow("meal-1")).thenReturn(meal);
        when(codeGenerator.generate()).thenReturn("PM-ABCDE");
        when(orderRepository.findByOrderCode("PM-ABCDE")).thenReturn(Optional.empty());
        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));
        when(orderMapper.toResponse(any(Order.class))).thenReturn(mock(OrderResponse.class));
    }

    private CreateOrderRequest request(PaymentMethod method, PaymentMode mode) {
        return new CreateOrderRequest("Maria Silva", "meal-1", null, null, null, LocalTime.of(12, 30),
                OrderType.DINE_IN, null, method, null, null, mode);
    }

    @Test
    void counterOrderIsReceivedAndSentToTheKitchenImmediately() {
        stubOrderPersistence();

        useCase.execute(request(PaymentMethod.CASH, PaymentMode.AT_COUNTER));

        verify(orderRepository).save(argThat(order -> order.getStatus() == OrderStatus.RECEIVED
                && order.getPaymentMode() == PaymentMode.AT_COUNTER && order.getConfirmedAt() == null));
        verify(eventPublisher).publishOrderCreated(any());
    }

    @Test
    void orderWithoutPaymentModeBehavesAsACounterOrder() {
        stubOrderPersistence();

        useCase.execute(new CreateOrderRequest("Maria Silva", "meal-1", null, null, null, LocalTime.of(12, 30),
                OrderType.DINE_IN, null, PaymentMethod.PIX, null, null));

        verify(orderRepository).save(argThat(order -> order.getStatus() == OrderStatus.RECEIVED
                && order.getPaymentMode() == PaymentMode.AT_COUNTER));
        verify(eventPublisher).publishOrderCreated(any());
    }

    @Test
    void onlineOrderWaitsForPaymentAndIsNotSentToTheKitchen() {
        stubOrderPersistence();

        assertThat(useCase.execute(request(PaymentMethod.PIX, PaymentMode.ONLINE))).isNotNull();

        verify(orderRepository).save(argThat(order -> order.getStatus() == OrderStatus.PENDING_PAYMENT
                && order.getPaymentMode() == PaymentMode.ONLINE && order.getConfirmedAt() == null));
        verify(eventPublisher, never()).publishOrderCreated(any());
    }

    @Test
    void onlineOrderRejectsAnyMethodOtherThanPix() {
        CreateOrderRequest request = request(PaymentMethod.CREDIT_CARD, PaymentMode.ONLINE);

        assertThatThrownBy(() -> useCase.execute(request)).isInstanceOf(InvalidPaymentModeException.class);

        verifyNoInteractions(menuService, orderRepository, eventPublisher);
    }

    /** Sem provedor pronto, o pedido ONLINE ficaria preso aguardando um pagamento que não pode ser criado. */
    @Test
    void anOnlineOrderIsRefusedBeforeAnythingIsSavedWhenOnlinePaymentIsUnavailable() {
        onlineAvailable = false;

        assertThatThrownBy(() -> useCase.execute(request(PaymentMethod.PIX, PaymentMode.ONLINE)))
                .isInstanceOf(com.pedacinhodemaria.shared.exception.PaymentNotAllowedException.class)
                .hasMessageContaining("indisponível");

        verify(orderRepository, never()).save(any(Order.class));
        verifyNoInteractions(codeGenerator, eventPublisher);
    }

    @Test
    void aCounterOrderIsStillAcceptedWhenOnlinePaymentIsUnavailable() {
        onlineAvailable = false;
        stubOrderPersistence();

        useCase.execute(request(PaymentMethod.PIX, PaymentMode.AT_COUNTER));

        verify(orderRepository).save(argThat(order -> order.getStatus() == OrderStatus.RECEIVED));
    }

    // ---------- Regras de negócio de pagamento (release candidate) ----------

    /** Balcão: as quatro formas presenciais vão direto para a cozinha, sem cobrança online nem espera por pagamento. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(PaymentMethod.class)
    void everyCounterPaymentMethodGoesStraightToTheKitchenWithoutAnyOnlinePayment(PaymentMethod method) {
        stubOrderPersistence();
        onlineAvailable = false; // nenhum provedor configurado: o balcão não depende dele

        assertThat(useCase.execute(request(method, PaymentMode.AT_COUNTER))).isNotNull();

        verify(orderRepository).save(argThat(order -> order.getStatus() == OrderStatus.RECEIVED
                && order.getPaymentMode() == PaymentMode.AT_COUNTER
                && order.getPaymentMethod() == method
                && order.getConfirmedAt() == null)); // confirmedAt só existe para pagamento online confirmado
        verify(eventPublisher).publishOrderCreated(any());
    }

    /** Online: só PIX. Dinheiro, crédito e débito são recusados antes de qualquer gravação. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = PaymentMethod.class, mode = org.junit.jupiter.params.provider.EnumSource.Mode.EXCLUDE, names = "PIX")
    void onlineRefusesEveryMethodThatIsNotPix(PaymentMethod method) {
        assertThatThrownBy(() -> useCase.execute(request(method, PaymentMode.ONLINE)))
                .isInstanceOf(InvalidPaymentModeException.class);

        verifyNoInteractions(menuService, orderRepository, eventPublisher);
    }

    /**
     * A entrega pelo WebSocket é o aviso, não o pedido: se ela falhar, o pedido de balcão já está gravado e o cliente
     * recebe a confirmação normalmente (a cozinha o vê na próxima sincronização da tela).
     */
    @Test
    void aCounterOrderIsKeptAndConfirmedToTheCustomerEvenWhenTheWebSocketPublishFails() {
        stubOrderPersistence();
        org.mockito.Mockito.doThrow(new org.springframework.messaging.MessageDeliveryException("broker fora"))
                .when(eventPublisher).publishOrderCreated(any());

        assertThat(useCase.execute(request(PaymentMethod.CASH, PaymentMode.AT_COUNTER))).isNotNull();

        verify(orderRepository).save(argThat(order -> order.getStatus() == OrderStatus.RECEIVED));
        verify(orderRepository, never()).delete(any());
    }
}
