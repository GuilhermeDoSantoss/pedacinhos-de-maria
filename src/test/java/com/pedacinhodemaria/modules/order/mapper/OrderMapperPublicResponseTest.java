package com.pedacinhodemaria.modules.order.mapper;

import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.OrderDrinkSnapshot;
import com.pedacinhodemaria.modules.order.domain.OrderExtraSnapshot;
import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.domain.OrderType;
import com.pedacinhodemaria.modules.order.domain.PaymentMethod;
import com.pedacinhodemaria.modules.order.domain.PaymentMode;
import com.pedacinhodemaria.modules.order.dto.PublicOrderResponse;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class OrderMapperPublicResponseTest {

    private final OrderMapper mapper = Mappers.getMapper(OrderMapper.class);

    private Order fullOrder() {
        return Order.builder()
                .orderCode("PM-K7R2M9QX")
                .customerName("Maria Silva Santos")
                .mealName("Feijoada")
                .mealPrice(new BigDecimal("28.90"))
                .mealPrepTimeMinutes(30)
                .sideDishName("Arroz")
                .sideDishPrice(new BigDecimal("3.00"))
                .extras(List.of(new OrderExtraSnapshot("e1", "Ovo", new BigDecimal("2.00"))))
                .drinks(List.of(new OrderDrinkSnapshot("d1", "Suco", new BigDecimal("6.00"))))
                .totalPrice(new BigDecimal("39.90"))
                .observation("Entregar no apartamento 52, sou alérgica a camarão")
                .phoneNumber("21999998888")
                .orderType(OrderType.TAKEAWAY)
                .needsDisposableCutlery(true)
                .pickupTime(LocalTime.of(12, 30))
                .paymentMethod(PaymentMethod.PIX)
                .paymentMode(PaymentMode.ONLINE)
                .status(OrderStatus.RECEIVED)
                .createdAt(Instant.parse("2026-11-06T12:00:00Z"))
                .confirmedAt(Instant.parse("2026-11-06T12:01:00Z"))
                .build();
    }

    @Test
    void publicViewKeepsWhatTheCustomerNeedsToFollowTheOrder() {
        PublicOrderResponse view = mapper.toPublicResponse(fullOrder());

        assertThat(view.orderCode()).isEqualTo("PM-K7R2M9QX");
        assertThat(view.mealName()).isEqualTo("Feijoada");
        assertThat(view.sideDishName()).isEqualTo("Arroz");
        assertThat(view.extras()).extracting(extra -> extra.extraName()).containsExactly("Ovo");
        assertThat(view.drinks()).extracting(drink -> drink.drinkName()).containsExactly("Suco");
        assertThat(view.totalPrice()).isEqualByComparingTo("39.90");
        assertThat(view.pickupTime()).isEqualTo(LocalTime.of(12, 30));
        assertThat(view.orderType()).isEqualTo(OrderType.TAKEAWAY);
        assertThat(view.needsDisposableCutlery()).isTrue();
        assertThat(view.paymentMethod()).isEqualTo(PaymentMethod.PIX);
        assertThat(view.paymentMode()).isEqualTo(PaymentMode.ONLINE);
        assertThat(view.status()).isEqualTo(OrderStatus.RECEIVED);
    }

    @Test
    void publicViewShowsOnlyTheFirstName() {
        assertThat(mapper.toPublicResponse(fullOrder()).customerName()).isEqualTo("Maria");
    }

    @Test
    void publicViewDoesNotCarryPhoneObservationOrSurnameInAnyField() {
        String everything = mapper.toPublicResponse(fullOrder()).toString();

        assertThat(everything).doesNotContain("21999998888");
        assertThat(everything).doesNotContain("apartamento");
        assertThat(everything).doesNotContain("alérgica");
        assertThat(everything).doesNotContain("Silva").doesNotContain("Santos");
    }

    @Test
    void orderWithoutExtrasOrDrinksYieldsEmptyListsNotNulls() {
        PublicOrderResponse view = mapper.toPublicResponse(Order.builder().orderCode("PM-ABCDE").customerName("Ana")
                .status(OrderStatus.RECEIVED).build());

        assertThat(view.extras()).isEmpty();
        assertThat(view.drinks()).isEmpty();
    }

    @Test
    void anOrderWithoutPaymentModeIsReportedAsPaidAtTheCounter() {
        // pedidos antigos não têm paymentMode gravado; Order.getPaymentMode() devolve AT_COUNTER
        PublicOrderResponse view = mapper.toPublicResponse(Order.builder().orderCode("PM-ABCDE").customerName("Ana")
                .status(OrderStatus.RECEIVED).build());

        assertThat(view.paymentMode()).isEqualTo(PaymentMode.AT_COUNTER);
    }
}
