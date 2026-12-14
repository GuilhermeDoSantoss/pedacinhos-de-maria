package com.pedacinhodemaria.modules.order.websocket;

import com.pedacinhodemaria.modules.order.dto.OrderResponse;
import com.pedacinhodemaria.modules.order.dto.OrderStatusChangedEvent;
import com.pedacinhodemaria.modules.order.dto.TimerStateChangedEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;

/**
 * Ponto único de publicação de eventos em tempo real. Os use cases dependem
 * desta classe, nunca de SimpMessagingTemplate diretamente — se um dia o
 * broker simples em memória for trocado por um broker relay externo
 * (RabbitMQ, necessário para múltiplas instâncias de backend atrás de um
 * load balancer), a mudança fica isolada na configuração do WebSocket
 * (WebSocketConfig) e aqui dentro; nenhum use case precisa saber que isso
 * aconteceu.
 *
 * Tópicos:
 *  - /topic/kitchen-orders           → todo evento relevante para a cozinha
 *  - /topic/order-status/{orderCode} → só o status do próprio pedido, para o cliente
 *
 * A publicação é um AVISO de melhor esforço e nunca lança exceção. Quando ela acontece o pedido (ou a mudança de
 * status) já está gravado: uma falha do broker não pode virar erro 500 para o cliente que acabou de pedir nem para a
 * cozinha, nem impedir o aviso seguinte. A falha fica no log (ORDER_EVENT_PUBLISH_FAILED) e a cozinha recupera o
 * estado pela consulta que a tela faz ao conectar, reconectar e periodicamente.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class OrderEventPublisher {

    private static final String KITCHEN_TOPIC = "/topic/kitchen-orders";
    private static final String CUSTOMER_TOPIC_PREFIX = "/topic/order-status/";

    private final SimpMessagingTemplate messagingTemplate;

    public void publishOrderCreated(OrderResponse order) {
        send(KITCHEN_TOPIC, new OrderCreatedMessage(order), "ORDER_CREATED", order.orderCode());
    }

    public void publishStatusChanged(OrderStatusChangedEvent event) {
        send(KITCHEN_TOPIC, event, "STATUS_CHANGED", event.orderCode());
        send(CUSTOMER_TOPIC_PREFIX + event.orderCode(), event, "STATUS_CHANGED", event.orderCode());
    }

    /** Pedido online liberado após o pagamento: a cozinha recebe o ticket e o cliente, o novo status. */
    public void publishOrderConfirmed(OrderResponse order) {
        send(KITCHEN_TOPIC, new OrderCreatedMessage(order), "ORDER_CONFIRMED", order.orderCode());
        send(CUSTOMER_TOPIC_PREFIX + order.orderCode(),
                new OrderStatusChangedEvent(order.orderCode(), order.status(), order.confirmedAt()),
                "ORDER_CONFIRMED", order.orderCode());
    }

    public void publishTimerStateChanged(TimerStateChangedEvent event) {
        send(KITCHEN_TOPIC, event, "TIMER_CHANGED", event.orderCode());
    }

    private void send(String destination, Object payload, String eventName, String orderCode) {
        try {
            messagingTemplate.convertAndSend(destination, payload);
        } catch (RuntimeException ex) {
            // Só o tipo do evento, o código do pedido e a classe do erro: o payload leva dados do cliente.
            log.error("ORDER_EVENT_PUBLISH_FAILED event={} orderCode={} audience={} errorType={}", eventName, orderCode,
                    KITCHEN_TOPIC.equals(destination) ? "kitchen" : "customer", ex.getClass().getSimpleName());
        }
    }

    /** Envelope simples só para diferenciar o tipo de evento no payload do tópico da cozinha. */
    public record OrderCreatedMessage(OrderResponse order) {
    }
}