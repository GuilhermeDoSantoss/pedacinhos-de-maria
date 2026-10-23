package com.pedacinhodemaria.modules.order.scheduler;

import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.TimerState;
import com.pedacinhodemaria.modules.order.repository.OrderRepository;
import com.pedacinhodemaria.modules.order.websocket.OrderEventPublisher;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderTimerServiceTest {

    @Mock private OrderRepository orderRepository;
    @Mock private OrderEventPublisher eventPublisher;

    @InjectMocks
    private OrderTimerService service;

    @Test
    void timerOfAnOnlineOrderStartsAtConfirmationNotAtCreation() {
        Order order = Order.builder().id("o1").orderCode("PM-ONL01").mealPrepTimeMinutes(30)
                .createdAt(Instant.now().minus(60, ChronoUnit.MINUTES))
                .confirmedAt(Instant.now())
                .build();
        when(orderRepository.findByStatusIn(any())).thenReturn(List.of(order));

        service.checkOrderTimers();

        verify(eventPublisher).publishTimerStateChanged(argThat(event ->
                "PM-ONL01".equals(event.orderCode()) && event.timerState() == TimerState.GREEN));
    }

    @Test
    void timerOfACounterOrderStillStartsAtCreation() {
        Order order = Order.builder().id("o2").orderCode("PM-CNT01").mealPrepTimeMinutes(30)
                .createdAt(Instant.now().minus(45, ChronoUnit.MINUTES))
                .build();
        when(orderRepository.findByStatusIn(any())).thenReturn(List.of(order));

        service.checkOrderTimers();

        verify(eventPublisher).publishTimerStateChanged(argThat(event ->
                "PM-CNT01".equals(event.orderCode()) && event.timerState() == TimerState.RED));
    }
}