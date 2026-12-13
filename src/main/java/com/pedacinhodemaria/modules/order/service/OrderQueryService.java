package com.pedacinhodemaria.modules.order.service;

import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.dto.OrderResponse;
import com.pedacinhodemaria.modules.order.dto.PublicOrderResponse;
import com.pedacinhodemaria.modules.order.repository.OrderRepository;
import com.pedacinhodemaria.modules.order.mapper.OrderMapper;
import com.pedacinhodemaria.shared.exception.OrderNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Comparator;
import java.util.List;

/**
 * Consultas de leitura, separadas dos use cases de escrita (CreateOrderUseCase,
 * UpdateOrderStatusUseCase) — nenhuma delas tem efeito colateral (não publica
 * evento, não muda estado), então não faz sentido misturá-las com as classes
 * que orquestram mutação + notificação.
 */
@Service
@RequiredArgsConstructor
public class OrderQueryService {

    private final OrderRepository orderRepository;
    private final OrderMapper orderMapper;

    /**
     * Consulta pública pelo orderCode (capability token), sem login. Devolve só a visão pública,
     * sem telefone nem observação. Código fora do formato esperado vira 404 sem ir ao banco.
     */
    public PublicOrderResponse getByOrderCode(String orderCode) {
        if (!OrderCodeGenerator.isWellFormedLookupCode(orderCode)) {
            throw new OrderNotFoundException("código inválido");
        }
        Order order = orderRepository.findByOrderCode(orderCode)
                .orElseThrow(() -> new OrderNotFoundException(orderCode));
        return orderMapper.toPublicResponse(order);
    }

    /**
     * Usado pelo Kitchen Dashboard ao carregar/recarregar — devolve timerState já calculado.
     * A ordem é a de chegada à cozinha (timerBase), não a de criação: um pedido online pago
     * depois não passa na frente dos que já estavam na fila.
     */
    public List<OrderResponse> getActiveOrders() {
        return orderRepository.findByStatusIn(OrderStatus.kitchenBoardStates()).stream()
                .sorted(Comparator.comparing(Order::timerBase))
                .map(orderMapper::toResponse)
                .toList();
    }
}
