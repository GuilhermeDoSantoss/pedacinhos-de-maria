package com.pedacinhodemaria.modules.payment.service;

import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.domain.PaymentMethod;
import com.pedacinhodemaria.modules.order.domain.PaymentMode;
import com.pedacinhodemaria.modules.order.repository.OrderRepository;
import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.domain.PaymentStatus;
import com.pedacinhodemaria.modules.payment.dto.PaymentResponse;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGateway;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayRequest;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayResponse;
import com.pedacinhodemaria.modules.payment.mapper.PaymentMapper;
import com.pedacinhodemaria.modules.payment.repository.PaymentRepository;
import com.pedacinhodemaria.shared.exception.OrderNotFoundException;
import com.pedacinhodemaria.shared.exception.PaymentNotAllowedException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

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
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CreatePaymentUseCaseOnlineRulesTest {

    private static final String ORDER_CODE = "PM-ONL01";

    @Mock private OrderRepository orderRepository;
    @Mock private PaymentRepository paymentRepository;
    @Mock private PaymentGateway paymentGateway;
    @Mock private PaymentMapper paymentMapper;
    @Mock private PaymentReconciliationService reconciliationService;

    @InjectMocks
    private CreatePaymentUseCase useCase;

    private void givenOrder(PaymentMode mode, OrderStatus status) {
        when(orderRepository.findByOrderCode(ORDER_CODE)).thenReturn(Optional.of(Order.builder().orderCode(ORDER_CODE)
                .paymentMode(mode).status(status).totalPrice(new BigDecimal("30.90")).build()));
    }

    private Payment attempt(PaymentStatus status) {
        return Payment.builder().paymentId("p-old").orderCode(ORDER_CODE).status(status).build();
    }

    private void givenAttempts(Payment... attempts) {
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc(ORDER_CODE)).thenReturn(List.of(attempts));
    }

    private void givenGatewayAnswersWithExpiry(Instant providerExpiry) {
        when(paymentGateway.createPayment(any(PaymentGatewayRequest.class)))
                .thenReturn(new PaymentGatewayResponse("ORD1", "qr-base64", "00020126pix", providerExpiry));
        when(paymentGateway.providerName()).thenReturn("SANDBOX");
        when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));
        when(paymentMapper.toResponse(any(Payment.class))).thenReturn(mock(PaymentResponse.class));
    }

    private Payment savedPayment() {
        ArgumentCaptor<Payment> saved = ArgumentCaptor.forClass(Payment.class);
        verify(paymentRepository).save(saved.capture());
        return saved.getValue();
    }

    @Test
    void unknownOrderIsRejected() {
        when(orderRepository.findByOrderCode(ORDER_CODE)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> useCase.execute(ORDER_CODE)).isInstanceOf(OrderNotFoundException.class);
    }

    @Test
    void counterOrderNeverGetsAnOnlineCharge() {
        givenOrder(PaymentMode.AT_COUNTER, OrderStatus.RECEIVED);

        assertThatThrownBy(() -> useCase.execute(ORDER_CODE)).isInstanceOf(PaymentNotAllowedException.class);

        verifyNoInteractions(paymentGateway, paymentRepository);
    }

    @Test
    void onlineOrderWaitingForPaymentGetsAPixChargeFromTheBackendAmountWithAFiveMinuteLimit() {
        givenOrder(PaymentMode.ONLINE, OrderStatus.PENDING_PAYMENT);
        givenAttempts();
        givenGatewayAnswersWithExpiry(Instant.now().plus(30, ChronoUnit.MINUTES));

        useCase.execute(ORDER_CODE);

        Payment payment = savedPayment();
        assertThat(payment.getAmount()).isEqualByComparingTo("30.90");
        assertThat(payment.getPaymentMethod()).isEqualTo(PaymentMethod.PIX);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(payment.getCopyPaste()).isEqualTo("00020126pix");
        assertThat(payment.getExpiresAt()).isBefore(Instant.now().plus(5, ChronoUnit.MINUTES).plusSeconds(2));
    }

    @Test
    void aProviderExpiryEarlierThanFiveMinutesIsKept() {
        Instant providerExpiry = Instant.now().plus(2, ChronoUnit.MINUTES);
        givenOrder(PaymentMode.ONLINE, OrderStatus.PENDING_PAYMENT);
        givenAttempts();
        givenGatewayAnswersWithExpiry(providerExpiry);

        useCase.execute(ORDER_CODE);

        assertThat(savedPayment().getExpiresAt()).isEqualTo(providerExpiry);
    }

    @Test
    void anActivePaymentIsReconciledAndReturnedWithoutCreatingAnotherCharge() {
        Payment active = attempt(PaymentStatus.PENDING);
        givenOrder(PaymentMode.ONLINE, OrderStatus.PENDING_PAYMENT);
        givenAttempts(active);
        when(paymentMapper.toResponse(active)).thenReturn(mock(PaymentResponse.class));

        useCase.execute(ORDER_CODE);

        verify(reconciliationService).reconcile(active);
        verify(paymentGateway, never()).createPayment(any());
        verify(paymentRepository, never()).save(any(Payment.class));
    }

    @Test
    void aPaidPaymentIsReturnedEvenAfterTheOrderWasAlreadyReleased() {
        Payment paid = attempt(PaymentStatus.PAID);
        givenOrder(PaymentMode.ONLINE, OrderStatus.RECEIVED);
        givenAttempts(paid);
        when(paymentMapper.toResponse(paid)).thenReturn(mock(PaymentResponse.class));

        assertThat(useCase.execute(ORDER_CODE)).isNotNull();

        verify(paymentGateway, never()).createPayment(any());
    }

    @Test
    void anExpiredAttemptAllowsANewChargeWhileTheOrderIsStillPending() {
        givenOrder(PaymentMode.ONLINE, OrderStatus.PENDING_PAYMENT);
        givenAttempts(attempt(PaymentStatus.EXPIRED));
        givenGatewayAnswersWithExpiry(Instant.now().plus(30, ChronoUnit.MINUTES));

        useCase.execute(ORDER_CODE);

        verify(paymentGateway).createPayment(any(PaymentGatewayRequest.class));
        assertThat(savedPayment().getPaymentId()).isNotEqualTo("p-old");
    }

    @Test
    void anOrderThatIsNoLongerWaitingForPaymentAndHasNoPaidChargeIsRejected() {
        givenOrder(PaymentMode.ONLINE, OrderStatus.CANCELLED);
        givenAttempts(attempt(PaymentStatus.EXPIRED));

        assertThatThrownBy(() -> useCase.execute(ORDER_CODE)).isInstanceOf(PaymentNotAllowedException.class);

        verify(paymentGateway, never()).createPayment(any());
    }
}