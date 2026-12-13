package com.pedacinhodemaria.modules.order.websocket;

import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.domain.TimerState;
import com.pedacinhodemaria.modules.order.dto.OrderResponse;
import com.pedacinhodemaria.modules.order.dto.OrderStatusChangedEvent;
import com.pedacinhodemaria.modules.order.dto.TimerStateChangedEvent;
import com.pedacinhodemaria.testsupport.logging.LogCapture;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A publicação em tempo real é um AVISO. O pedido e a mudança de status já estão gravados quando ela acontece:
 * uma falha do broker não pode virar erro para o cliente nem para a cozinha, nem impedir os demais avisos.
 */
class OrderEventPublisherTest {

    private static final String KITCHEN = "/topic/kitchen-orders";

    private final SimpMessagingTemplate template = mock(SimpMessagingTemplate.class);
    private final OrderEventPublisher publisher = new OrderEventPublisher(template);

    private static OrderResponse order(String code) {
        OrderResponse response = mock(OrderResponse.class);
        when(response.orderCode()).thenReturn(code);
        when(response.status()).thenReturn(OrderStatus.RECEIVED);
        return response;
    }

    @Test
    void publicaOPedidoNovoNoTopicoDaCozinha() {
        publisher.publishOrderCreated(order("PM-ABCDE"));

        verify(template).convertAndSend(eq(KITCHEN), any(OrderEventPublisher.OrderCreatedMessage.class));
    }

    @Test
    void falhaDoBrokerNaoViraExcecaoParaQuemCriouOPedido() {
        doThrow(new MessageDeliveryException("broker fora")).when(template).convertAndSend(eq(KITCHEN), any(Object.class));

        try (LogCapture log = LogCapture.of(OrderEventPublisher.class)) {
            assertThatCode(() -> publisher.publishOrderCreated(order("PM-ABCDE"))).doesNotThrowAnyException();

            assertThat(log.messages()).anyMatch(m -> m.contains("ORDER_EVENT_PUBLISH_FAILED") && m.contains("PM-ABCDE"));
        }
    }

    @Test
    void falhaNoTopicoDaCozinhaNaoImpedeOAvisoAoCliente() {
        doThrow(new MessageDeliveryException("broker fora")).when(template).convertAndSend(eq(KITCHEN), any(Object.class));
        OrderStatusChangedEvent event = new OrderStatusChangedEvent("PM-ABCDE", OrderStatus.READY, Instant.now());

        assertThatCode(() -> publisher.publishStatusChanged(event)).doesNotThrowAnyException();

        verify(template).convertAndSend("/topic/order-status/PM-ABCDE", (Object) event);
    }

    @Test
    void confirmacaoDePagamentoETimerTambemNaoPropagamFalha() {
        doThrow(new IllegalStateException("inesperado")).when(template).convertAndSend(any(String.class), any(Object.class));

        assertThatCode(() -> publisher.publishOrderConfirmed(order("PM-ABCDE"))).doesNotThrowAnyException();
        assertThatCode(() -> publisher.publishTimerStateChanged(new TimerStateChangedEvent("PM-ABCDE", TimerState.RED, 40)))
                .doesNotThrowAnyException();
    }
}
