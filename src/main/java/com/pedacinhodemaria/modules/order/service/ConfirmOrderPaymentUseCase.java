package com.pedacinhodemaria.modules.order.service;

import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.dto.OrderResponse;
import com.pedacinhodemaria.modules.order.mapper.OrderMapper;
import com.pedacinhodemaria.modules.order.repository.OrderRepository;
import com.pedacinhodemaria.modules.order.websocket.OrderEventPublisher;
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
 * Libera para a cozinha o pedido online cujo pagamento foi confirmado.
 *
 * Idempotente por construção: a atualização é condicional (status == PENDING_PAYMENT), então só uma
 * chamada confirma o pedido e publica. Confirmações repetidas, concorrentes ou reentregues são no-op.
 * O estado persistido é a fonte de verdade: falha no WebSocket não desfaz a confirmação, e a cozinha
 * enxerga o pedido ao recarregar.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ConfirmOrderPaymentUseCase {

    private final MongoTemplate mongoTemplate;
    private final OrderRepository orderRepository;
    private final OrderMapper orderMapper;
    private final OrderEventPublisher eventPublisher;

    /** @return true se esta chamada confirmou o pedido; false se já estava confirmado ou não existe */
    public boolean execute(String orderCode) {
        Instant now = Instant.now();
        Order confirmed = mongoTemplate.findAndModify(
                Query.query(Criteria.where("orderCode").is(orderCode).and("status").is(OrderStatus.PENDING_PAYMENT)),
                new Update().set("status", OrderStatus.RECEIVED).set("confirmedAt", now).set("updatedAt", now),
                FindAndModifyOptions.options().returnNew(true),
                Order.class);

        if (confirmed == null) {
            if (orderRepository.findByOrderCode(orderCode).isEmpty()) {
                log.warn("PAYMENT_WITHOUT_ORDER orderCode={}", orderCode);
            }
            return false;
        }

        log.info("Pedido {} confirmado e liberado para a cozinha", orderCode);
        publishSafely(orderMapper.toResponse(confirmed));
        return true;
    }

    private void publishSafely(OrderResponse response) {
        try {
            eventPublisher.publishOrderConfirmed(response);
        } catch (RuntimeException ex) {
            log.error("ORDER_CONFIRMED_PUBLISH_FAILED orderCode={}", response.orderCode(), ex);
        }
    }
}