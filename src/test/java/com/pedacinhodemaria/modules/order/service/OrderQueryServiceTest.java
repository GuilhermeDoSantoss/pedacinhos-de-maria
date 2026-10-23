package com.pedacinhodemaria.modules.order.service;

import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.mapper.OrderMapper;
import com.pedacinhodemaria.modules.order.repository.OrderRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderQueryServiceTest {

    @Mock private OrderRepository orderRepository;
    @Mock private OrderMapper orderMapper;

    @InjectMocks
    private OrderQueryService service;

    @Test
    void kitchenBoardIsOrderedByWhenTheOrderReachedTheKitchen() {
        Instant t0 = Instant.parse("2026-10-22T12:00:00Z");
        // criado primeiro, mas pago (liberado para a cozinha) só 50 min depois
        Order paidLate = Order.builder().orderCode("PM-LATE1").createdAt(t0).confirmedAt(t0.plusSeconds(3000)).build();
        Order counter = Order.builder().orderCode("PM-CNT01").createdAt(t0.plusSeconds(600)).build();
        Order first = Order.builder().orderCode("PM-FIRST").createdAt(t0.plusSeconds(60)).build();
        when(orderRepository.findByStatusIn(any())).thenReturn(List.of(paidLate, counter, first));

        service.getActiveOrders();

        ArgumentCaptor<Order> mapped = ArgumentCaptor.forClass(Order.class);
        verify(orderMapper, times(3)).toResponse(mapped.capture());
        assertThat(mapped.getAllValues()).extracting(Order::getOrderCode)
                .containsExactly("PM-FIRST", "PM-CNT01", "PM-LATE1");
    }

    @Test
    void kitchenBoardNeverRequestsOrdersWaitingForPayment() {
        when(orderRepository.findByStatusIn(any())).thenReturn(List.of());

        service.getActiveOrders();

        verify(orderRepository).findByStatusIn(argThat(statuses ->
                statuses.contains(OrderStatus.RECEIVED) && !statuses.contains(OrderStatus.PENDING_PAYMENT)));
    }
}