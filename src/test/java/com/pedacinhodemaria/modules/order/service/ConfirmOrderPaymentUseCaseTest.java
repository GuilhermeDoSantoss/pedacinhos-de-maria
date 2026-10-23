package com.pedacinhodemaria.modules.order.service;

import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.dto.OrderResponse;
import com.pedacinhodemaria.modules.order.mapper.OrderMapper;
import com.pedacinhodemaria.modules.order.repository.OrderRepository;
import com.pedacinhodemaria.modules.order.websocket.OrderEventPublisher;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ConfirmOrderPaymentUseCaseTest {

    @Mock private MongoTemplate mongoTemplate;
    @Mock private OrderRepository orderRepository;
    @Mock private OrderMapper orderMapper;
    @Mock private OrderEventPublisher eventPublisher;

    @InjectMocks
    private ConfirmOrderPaymentUseCase useCase;

    private void givenConfirmationResult(Order result) {
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class), eq(Order.class)))
                .thenReturn(result);
    }

    @Test
    void confirmsAPendingOrderAndPublishesToKitchenAndCustomer() {
        Order confirmed = Order.builder().orderCode("PM-ONL01").status(OrderStatus.RECEIVED).build();
        OrderResponse response = mock(OrderResponse.class);
        givenConfirmationResult(confirmed);
        when(orderMapper.toResponse(confirmed)).thenReturn(response);

        assertThat(useCase.execute("PM-ONL01")).isTrue();

        verify(eventPublisher).publishOrderConfirmed(response);
    }

    @Test
    void onlyAPendingPaymentOrderIsEligibleForConfirmation() {
        givenConfirmationResult(null);
        when(orderRepository.findByOrderCode("PM-ONL01")).thenReturn(Optional.of(Order.builder().build()));

        useCase.execute("PM-ONL01");

        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        verify(mongoTemplate).findAndModify(query.capture(), any(Update.class), any(FindAndModifyOptions.class), eq(Order.class));
        assertThat(query.getValue().getQueryObject().get("orderCode")).isEqualTo("PM-ONL01");
        assertThat(query.getValue().getQueryObject().get("status")).isEqualTo(OrderStatus.PENDING_PAYMENT);
    }

    @Test
    void repeatedConfirmationIsANoOpWithoutPublishing() {
        givenConfirmationResult(null);
        when(orderRepository.findByOrderCode("PM-ONL01")).thenReturn(Optional.of(Order.builder().build()));

        assertThat(useCase.execute("PM-ONL01")).isFalse();

        verify(eventPublisher, never()).publishOrderConfirmed(any());
    }

    @Test
    void paymentWithoutOrderIsReportedAsNotConfirmed() {
        givenConfirmationResult(null);
        when(orderRepository.findByOrderCode("PM-GONE1")).thenReturn(Optional.empty());

        assertThat(useCase.execute("PM-GONE1")).isFalse();

        verify(eventPublisher, never()).publishOrderConfirmed(any());
    }

    @Test
    void websocketFailureDoesNotUndoTheConfirmation() {
        Order confirmed = Order.builder().orderCode("PM-ONL01").status(OrderStatus.RECEIVED).build();
        OrderResponse response = mock(OrderResponse.class);
        givenConfirmationResult(confirmed);
        when(orderMapper.toResponse(confirmed)).thenReturn(response);
        doThrow(new IllegalStateException("broker fora do ar")).when(eventPublisher).publishOrderConfirmed(response);

        assertThat(useCase.execute("PM-ONL01")).isTrue();
    }
}