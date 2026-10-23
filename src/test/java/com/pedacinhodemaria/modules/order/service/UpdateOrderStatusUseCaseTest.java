package com.pedacinhodemaria.modules.order.service;

import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.dto.OrderResponse;
import com.pedacinhodemaria.modules.order.mapper.OrderMapper;
import com.pedacinhodemaria.modules.order.repository.OrderRepository;
import com.pedacinhodemaria.modules.order.websocket.OrderEventPublisher;
import com.pedacinhodemaria.shared.exception.InvalidOrderStateException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UpdateOrderStatusUseCaseTest {

    @Mock private OrderRepository orderRepository;
    @Mock private OrderMapper orderMapper;
    @Mock private OrderEventPublisher eventPublisher;

    @InjectMocks
    private UpdateOrderStatusUseCase useCase;

    @Test
    void kitchenCannotReleaseAnOrderThatIsWaitingForPayment() {
        Order pending = Order.builder().orderCode("PM-ONL01").status(OrderStatus.PENDING_PAYMENT).build();
        when(orderRepository.findByOrderCode("PM-ONL01")).thenReturn(Optional.of(pending));

        assertThatThrownBy(() -> useCase.execute("PM-ONL01", OrderStatus.RECEIVED))
                .isInstanceOf(InvalidOrderStateException.class);
        assertThatThrownBy(() -> useCase.execute("PM-ONL01", OrderStatus.PREPARING))
                .isInstanceOf(InvalidOrderStateException.class);
        assertThatThrownBy(() -> useCase.execute("PM-ONL01", OrderStatus.CANCELLED))
                .isInstanceOf(InvalidOrderStateException.class);

        verify(orderRepository, never()).save(any(Order.class));
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void movesAReceivedOrderToPreparingAndPublishesTheStatusChange() {
        Order received = Order.builder().orderCode("PM-CNT01").status(OrderStatus.RECEIVED).build();
        when(orderRepository.findByOrderCode("PM-CNT01")).thenReturn(Optional.of(received));
        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));
        when(orderMapper.toResponse(any(Order.class))).thenReturn(mock(OrderResponse.class));

        useCase.execute("PM-CNT01", OrderStatus.PREPARING);

        verify(eventPublisher).publishStatusChanged(org.mockito.ArgumentMatchers.argThat(event ->
                event.newStatus() == OrderStatus.PREPARING && "PM-CNT01".equals(event.orderCode())));
    }

    @Test
    void stillRejectsTransitionsTheDomainDoesNotAllow() {
        Order received = Order.builder().orderCode("PM-CNT02").status(OrderStatus.RECEIVED).build();
        when(orderRepository.findByOrderCode("PM-CNT02")).thenReturn(Optional.of(received));

        assertThatThrownBy(() -> useCase.execute("PM-CNT02", OrderStatus.DELIVERED))
                .isInstanceOf(InvalidOrderStateException.class);
        verify(orderRepository, never()).save(any(Order.class));
    }
}