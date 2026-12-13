package com.pedacinhodemaria.modules.order.service;

import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.dto.OrderResponse;
import com.pedacinhodemaria.modules.order.mapper.OrderMapper;
import com.pedacinhodemaria.modules.order.repository.OrderRepository;
import com.pedacinhodemaria.modules.order.websocket.OrderEventPublisher;
import com.pedacinhodemaria.shared.exception.InvalidOrderStateException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.ArgumentCaptor;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UpdateOrderStatusUseCaseTest {

    @Mock private MongoTemplate mongoTemplate;
    @Mock private OrderRepository orderRepository;
    @Mock private OrderMapper orderMapper;
    @Mock private OrderEventPublisher eventPublisher;

    @InjectMocks
    private UpdateOrderStatusUseCase useCase;

    @Test
    void kitchenCannotReleaseAnOrderThatIsWaitingForPayment() {
        Order pending = Order.builder().orderCode("PM-ONL01").status(OrderStatus.PENDING_PAYMENT).build();
        when(orderRepository.findByOrderCode("PM-ONL01")).thenReturn(Optional.of(pending));

        assertThatThrownBy(() -> useCase.execute("PM-ONL01", OrderStatus.RECEIVED))
                .isInstanceOf(InvalidOrderStateException.class);
        assertThatThrownBy(() -> useCase.execute("PM-ONL01", OrderStatus.PREPARING))
                .isInstanceOf(InvalidOrderStateException.class);
        assertThatThrownBy(() -> useCase.execute("PM-ONL01", OrderStatus.CANCELLED))
                .isInstanceOf(InvalidOrderStateException.class);

        verify(orderRepository, never()).save(any(Order.class));
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void movesAReceivedOrderToPreparingAndPublishesTheStatusChange() {
        Order received = Order.builder().orderCode("PM-CNT01").status(OrderStatus.RECEIVED).build();
        when(orderRepository.findByOrderCode("PM-CNT01")).thenReturn(Optional.of(received));
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class), eq(Order.class)))
                .thenReturn(Order.builder().orderCode("PM-CNT01").status(OrderStatus.PREPARING).build());
        when(orderMapper.toResponse(any(Order.class))).thenReturn(mock(OrderResponse.class));

        useCase.execute("PM-CNT01", OrderStatus.PREPARING);

        verify(eventPublisher).publishStatusChanged(org.mockito.ArgumentMatchers.argThat(event ->
                event.newStatus() == OrderStatus.PREPARING && "PM-CNT01".equals(event.orderCode())));
    }

    @Test
    void stillRejectsTransitionsTheDomainDoesNotAllow() {
        Order received = Order.builder().orderCode("PM-CNT02").status(OrderStatus.RECEIVED).build();
        when(orderRepository.findByOrderCode("PM-CNT02")).thenReturn(Optional.of(received));

        assertThatThrownBy(() -> useCase.execute("PM-CNT02", OrderStatus.DELIVERED))
                .isInstanceOf(InvalidOrderStateException.class);
        verify(orderRepository, never()).save(any(Order.class));
    }

    @Test
    void theWriteIsConditionalOnTheStatusThatWasValidated() {
        Order received = Order.builder().orderCode("PM-CNT03").status(OrderStatus.RECEIVED).build();
        when(orderRepository.findByOrderCode("PM-CNT03")).thenReturn(Optional.of(received));
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class), eq(Order.class)))
                .thenReturn(Order.builder().orderCode("PM-CNT03").status(OrderStatus.PREPARING).build());
        when(orderMapper.toResponse(any(Order.class))).thenReturn(mock(OrderResponse.class));

        useCase.execute("PM-CNT03", OrderStatus.PREPARING);

        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongoTemplate).findAndModify(query.capture(), update.capture(), any(FindAndModifyOptions.class), eq(Order.class));
        assertThat(query.getValue().getQueryObject().get("orderCode")).isEqualTo("PM-CNT03");
        assertThat(query.getValue().getQueryObject().get("status")).isEqualTo(OrderStatus.RECEIVED);
        assertThat(update.getValue().getUpdateObject().get("$set", org.bson.Document.class).get("status"))
                .isEqualTo(OrderStatus.PREPARING);
        verify(orderRepository, never()).save(any(Order.class));
    }

    @Test
    void aConcurrentChangeIsReportedAsConflictAndNothingIsPublished() {
        // Outra requisição cancelou o pedido entre a leitura e a gravação: a escrita condicional não encontra mais
        // o pedido em RECEIVED. Sem a condição, esta chamada devolveria o pedido cancelado para PREPARING.
        Order received = Order.builder().orderCode("PM-CNT04").status(OrderStatus.RECEIVED).build();
        Order cancelled = Order.builder().orderCode("PM-CNT04").status(OrderStatus.CANCELLED).build();
        when(orderRepository.findByOrderCode("PM-CNT04")).thenReturn(Optional.of(received), Optional.of(cancelled));
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class), eq(Order.class)))
                .thenReturn(null);

        assertThatThrownBy(() -> useCase.execute("PM-CNT04", OrderStatus.PREPARING))
                .isInstanceOf(InvalidOrderStateException.class)
                .hasMessageContaining("CANCELLED");

        verify(orderRepository, never()).save(any(Order.class));
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void aRepeatedAdvanceLosesTheRaceAndDoesNotPublishTwice() {
        // Duas requisições iguais (clique repetido, retry) leram RECEIVED; a primeira gravou PREPARING.
        Order received = Order.builder().orderCode("PM-CNT05").status(OrderStatus.RECEIVED).build();
        Order preparing = Order.builder().orderCode("PM-CNT05").status(OrderStatus.PREPARING).build();
        when(orderRepository.findByOrderCode("PM-CNT05")).thenReturn(Optional.of(received), Optional.of(preparing));
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class), eq(Order.class)))
                .thenReturn(null);

        assertThatThrownBy(() -> useCase.execute("PM-CNT05", OrderStatus.PREPARING))
                .isInstanceOf(InvalidOrderStateException.class);
        verifyNoInteractions(eventPublisher);
    }
}
