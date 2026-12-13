package com.pedacinhodemaria.modules.order.service;

import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.dto.OrderResponse;
import com.pedacinhodemaria.modules.order.dto.OrderStatusChangedEvent;
import com.pedacinhodemaria.modules.order.repository.OrderRepository;
import com.pedacinhodemaria.modules.order.mapper.OrderMapper;
import com.pedacinhodemaria.modules.order.websocket.OrderEventPublisher;
import com.pedacinhodemaria.shared.exception.InvalidOrderStateException;
import com.pedacinhodemaria.shared.exception.OrderNotFoundException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

import java.time.Instant;

/**
 * Move um pedido entre colunas do Kitchen Dashboard.
 *
 * A validação de transição vive em OrderStatus.canTransitionTo, não aqui —
 * este use case só orquestra: busca, valida, persiste, publica evento.
 * Isso mantém a regra de negócio (quais transições existem) no domínio,
 * onde qualquer novo desenvolvedor vai procurá-la primeiro.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class UpdateOrderStatusUseCase {

    private final MongoTemplate mongoTemplate;
    private final OrderRepository orderRepository;
    private final OrderMapper orderMapper;
    private final OrderEventPublisher eventPublisher;

    /**
     * Busca por orderCode, não pelo id interno do Mongo — OrderResponse
     * (o que o Kitchen Dashboard recebe) nunca expõe o id interno, só o
     * orderCode. Usar o id aqui exigiria vazar um detalhe de implementação
     * do banco para o frontend só para permitir esta chamada.
     *
     * Pedido PENDING_PAYMENT não pode ser movido por aqui: só a confirmação do
     * pagamento o libera para a cozinha. Sem esta guarda, a transição permitida
     * pelo domínio (PENDING_PAYMENT → RECEIVED) deixaria a equipe liberar um
     * pedido não pago, sem confirmedAt e sem que o quadro o receba.
     *
     * A gravação é condicional ao status que foi validado (mesmo padrão de ConfirmOrderPaymentUseCase). Sem isso,
     * duas requisições simultâneas liam o mesmo status, ambas passavam na validação e a última a gravar vencia:
     * um pedido cancelado podia voltar para PREPARING e um avanço repetido publicava o evento duas vezes. Só o
     * status e updatedAt são gravados, então a mudança também não sobrescreve outros campos do pedido.
     *
     * @throws OrderNotFoundException se o orderCode não corresponder a nenhum pedido
     * @throws InvalidOrderStateException se a transição não for permitida pela máquina de estados, ou se o
     *         status mudou entre a leitura e a gravação (409: a cozinha recarrega e vê o estado real)
     */
    public OrderResponse execute(String orderCode, OrderStatus newStatus) {
        Order order = orderRepository.findByOrderCode(orderCode)
                .orElseThrow(() -> new OrderNotFoundException(orderCode));

        if (order.getStatus() == OrderStatus.PENDING_PAYMENT || !order.getStatus().canTransitionTo(newStatus)) {
            throw new InvalidOrderStateException(order.getStatus(), newStatus);
        }

        OrderStatus validatedStatus = order.getStatus();
        Instant now = Instant.now();
        Order saved = mongoTemplate.findAndModify(
                Query.query(Criteria.where("orderCode").is(orderCode).and("status").is(validatedStatus)),
                new Update().set("status", newStatus).set("updatedAt", now),
                FindAndModifyOptions.options().returnNew(true),
                Order.class);

        if (saved == null) {
            OrderStatus current = orderRepository.findByOrderCode(orderCode)
                    .map(Order::getStatus)
                    .orElseThrow(() -> new OrderNotFoundException(orderCode));
            log.warn("ORDER_STATUS_CONFLICT expected={} current={} attempted={}", validatedStatus, current, newStatus);
            throw new InvalidOrderStateException(current, newStatus);
        }

        log.info("Pedido {} mudou de status para {}", saved.getOrderCode(), newStatus);

        eventPublisher.publishStatusChanged(
                new OrderStatusChangedEvent(saved.getOrderCode(), newStatus, saved.getUpdatedAt()));

        return orderMapper.toResponse(saved);
    }
}
