package com.pedacinhodemaria.modules.payment.service;

import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.domain.PaymentMode;
import com.pedacinhodemaria.modules.order.repository.OrderRepository;
import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.domain.PaymentStatus;
import com.pedacinhodemaria.modules.payment.dto.PaymentResponse;
import com.pedacinhodemaria.modules.payment.mapper.PaymentMapper;
import com.pedacinhodemaria.modules.payment.repository.PaymentRepository;
import com.pedacinhodemaria.shared.exception.PaymentNotAllowedException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Prazo operacional de 5 minutos mostrado ao cliente, separado da validade da cobrança no provedor: vencê-lo
 * nunca encerra a tentativa nem libera outra cobrança sem a confirmação do provedor. O cálculo do prazo e a
 * cobrança que nasce vencida estão em PaymentChargeCreatorTest.
 */
@ExtendWith(MockitoExtension.class)
class CreatePaymentUseCaseCustomerWindowTest {

    private static final String ORDER_CODE = "PM-WIN01";

    @Mock private OrderRepository orderRepository;
    @Mock private PaymentRepository paymentRepository;
    @Mock private PaymentMapper paymentMapper;
    @Mock private PaymentReconciliationService reconciliationService;
    @Mock private PaymentChargeCreator chargeCreator;

    @InjectMocks
    private CreatePaymentUseCase useCase;

    private void givenWaitingOnlineOrder() {
        when(orderRepository.findByOrderCode(ORDER_CODE)).thenReturn(Optional.of(Order.builder().orderCode(ORDER_CODE)
                .paymentMode(PaymentMode.ONLINE).status(OrderStatus.PENDING_PAYMENT)
                .totalPrice(new BigDecimal("30.90")).build()));
    }

    private Payment attempt(PaymentStatus status, Instant expiresAt) {
        return Payment.builder().paymentId("p1").orderCode(ORDER_CODE).status(status)
                .providerTransactionId("ORD-p1").copyPaste("00020126pix").expiresAt(expiresAt).build();
    }

    @ParameterizedTest
    @CsvSource({"30,5", "2,2", "5,5", "-1,-1"})
    void theDeadlineIsTheEarlierOfTheProviderExpiryAndTheFiveMinuteWindow(long providerMinutes, long expectedMinutes) {
        Instant readyAt = Instant.parse("2026-10-29T12:00:00Z");

        Instant deadline = PaymentChargeCreator.customerDeadline(readyAt.plus(providerMinutes, ChronoUnit.MINUTES), readyAt);

        assertThat(deadline).isEqualTo(readyAt.plus(expectedMinutes, ChronoUnit.MINUTES));
    }

    @Test
    void withoutAProviderExpiryTheDeadlineIsTheFiveMinuteWindow() {
        Instant readyAt = Instant.parse("2026-10-29T12:00:00Z");

        assertThat(PaymentChargeCreator.customerDeadline(null, readyAt)).isEqualTo(readyAt.plusSeconds(300));
    }

    @Test
    void anAttemptPastTheWindowThatTheProviderStillHoldsBlocksANewChargeAndIsNeverEndedByTheClock() {
        Payment pending = attempt(PaymentStatus.PENDING, Instant.now().minusSeconds(1));
        givenWaitingOnlineOrder();
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc(ORDER_CODE)).thenReturn(List.of(pending));

        assertThatThrownBy(() -> useCase.execute(ORDER_CODE))
                .isInstanceOfSatisfying(PaymentNotAllowedException.class, ex -> {
                    assertThat(ex.getHttpStatus()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(ex.getMessage()).contains("encerrando");
                });

        verify(reconciliationService).reconcile(pending);
        verify(chargeCreator, never()).createNew(any(Order.class));
        assertThat(pending.getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(pending.getEvents()).isEmpty();
    }

    @Test
    void anAttemptPastTheWindowThatReconciliationConfirmedAsEndedAllowsANewCharge() {
        Payment pending = attempt(PaymentStatus.PENDING, Instant.now().minusSeconds(1));
        Payment cancelled = attempt(PaymentStatus.CANCELLED, pending.getExpiresAt());
        Payment created = Payment.builder().paymentId("p2").orderCode(ORDER_CODE).status(PaymentStatus.PENDING).build();
        givenWaitingOnlineOrder();
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc(ORDER_CODE))
                .thenReturn(List.of(pending), List.of(cancelled));
        when(chargeCreator.createNew(any(Order.class))).thenReturn(created);
        when(paymentMapper.toResponse(created)).thenReturn(mock(PaymentResponse.class));

        useCase.execute(ORDER_CODE);

        verify(reconciliationService).reconcile(pending);
        verify(chargeCreator).createNew(any(Order.class));
    }

    @Test
    void aChargePaidWhileItWasBeingClosedIsRecognisedEvenPastTheWindow() {
        Payment pending = attempt(PaymentStatus.PENDING, Instant.now().minusSeconds(1));
        Payment paid = attempt(PaymentStatus.PAID, pending.getExpiresAt());
        givenWaitingOnlineOrder();
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc(ORDER_CODE))
                .thenReturn(List.of(pending), List.of(paid));
        when(paymentMapper.toResponse(paid)).thenReturn(mock(PaymentResponse.class));

        assertThat(useCase.execute(ORDER_CODE)).isNotNull();

        verify(paymentMapper).toResponse(paid);
        verify(chargeCreator, never()).createNew(any(Order.class));
    }

    @Test
    void anAttemptInsideTheWindowIsReturnedWithoutBlocking() {
        Payment pending = attempt(PaymentStatus.PENDING, Instant.now().plus(3, ChronoUnit.MINUTES));
        givenWaitingOnlineOrder();
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc(ORDER_CODE)).thenReturn(List.of(pending));
        when(paymentMapper.toResponse(pending)).thenReturn(mock(PaymentResponse.class));

        assertThat(useCase.execute(ORDER_CODE)).isNotNull();

        verify(reconciliationService).reconcile(pending);
        verify(chargeCreator, never()).createNew(any(Order.class));
    }
}
