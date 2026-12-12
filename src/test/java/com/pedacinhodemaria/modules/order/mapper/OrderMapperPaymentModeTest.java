package com.pedacinhodemaria.modules.order.mapper;

import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.domain.OrderType;
import com.pedacinhodemaria.modules.order.domain.PaymentMethod;
import com.pedacinhodemaria.modules.order.domain.PaymentMode;
import com.pedacinhodemaria.modules.order.domain.TimerState;
import com.pedacinhodemaria.modules.order.dto.OrderResponse;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class OrderMapperPaymentModeTest {

    private final OrderMapper mapper = Mappers.getMapper(OrderMapper.class);

    private Order.OrderBuilder baseOrder() {
        return Order.builder().orderCode("PM-TEST1").customerName("Ana").mealName("Feijoada").mealPrepTimeMinutes(30)
                .extras(List.of()).drinks(List.of()).orderType(OrderType.DINE_IN)
                .paymentMethod(PaymentMethod.PIX).status(OrderStatus.RECEIVED);
    }

    @Test
    void onlineOrderTimerStartsAtConfirmationAndResponseExposesPaymentModeAndConfirmedAt() {
        Instant confirmedAt = Instant.now();
        Order order = baseOrder().paymentMode(PaymentMode.ONLINE)
                .createdAt(Instant.now().minus(45, ChronoUnit.MINUTES)) // criado há 45 min, pago agora
                .confirmedAt(confirmedAt).build();

        OrderResponse response = mapper.toResponse(order);

        assertThat(response.timerState()).isEqualTo(TimerState.GREEN);
        assertThat(response.paymentMode()).isEqualTo(PaymentMode.ONLINE);
        assertThat(response.confirmedAt()).isEqualTo(confirmedAt);
    }

    @Test
    void legacyOrderWithoutPaymentModeIsExposedAsCounterOrder() {
        OrderResponse response = mapper.toResponse(baseOrder().createdAt(Instant.now()).build());

        assertThat(response.paymentMode()).isEqualTo(PaymentMode.AT_COUNTER);
        assertThat(response.confirmedAt()).isNull();
    }
}