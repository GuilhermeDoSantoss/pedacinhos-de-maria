package com.pedacinhodemaria.modules.order.dto;

import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.domain.OrderType;
import com.pedacinhodemaria.modules.order.domain.PaymentMethod;
import com.pedacinhodemaria.modules.order.domain.PaymentMode;

import java.math.BigDecimal;
import java.time.LocalTime;
import java.util.List;

/**
 * Visão pública do pedido, devolvida em GET /api/v1/orders/{orderCode}, que não exige login.
 *
 * Quem conhece o código vê só o necessário para acompanhar o pedido. Ficam de fora telefone,
 * observação (texto livre, pode conter dados pessoais), sobrenome, datas internas e preços
 * unitários. O nome sai só com o primeiro nome, o suficiente para o cliente reconhecer o pedido.
 *
 * Os campos são exatamente os que o Customer App lê na tela de confirmação. A visão completa
 * (OrderResponse) continua restrita à cozinha e à resposta de criação do próprio pedido.
 * Adicionar um campo aqui expõe esse dado a qualquer pessoa com o código: avalie antes.
 */
public record PublicOrderResponse(
        String orderCode,
        String customerName,
        String mealName,
        String sideDishName,
        List<OrderExtraResponse> extras,
        List<OrderDrinkResponse> drinks,
        BigDecimal totalPrice,
        LocalTime pickupTime,
        OrderType orderType,
        Boolean needsDisposableCutlery,
        PaymentMethod paymentMethod,
        PaymentMode paymentMode,
        OrderStatus status
) {

    /** Primeiro nome (texto até o primeiro espaço); vazio se não houver nome. */
    public static String firstName(String fullName) {
        if (fullName == null) {
            return "";
        }
        String trimmed = fullName.strip();
        int firstSpace = trimmed.indexOf(' ');
        return firstSpace < 0 ? trimmed : trimmed.substring(0, firstSpace);
    }
}
