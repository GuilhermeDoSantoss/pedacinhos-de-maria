package com.pedacinhodemaria.modules.payment.service;

import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.domain.PaymentMode;
import com.pedacinhodemaria.modules.order.repository.OrderRepository;
import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.domain.PaymentStatus;
import com.pedacinhodemaria.modules.payment.dto.PaymentResponse;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGateway;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayInvalidResponseException;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayRequest;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayResponse;
import com.pedacinhodemaria.modules.payment.mapper.PaymentMapper;
import com.pedacinhodemaria.modules.payment.repository.PaymentRepository;
import com.pedacinhodemaria.shared.exception.PaymentNotAllowedException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.time.Duration;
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

/**
 * Prazo operacional de 5 minutos mostrado ao cliente, separado da validade da cobrança no provedor: o prazo
 * começa quando a cobrança está pronta, e vencê-lo nunca encerra a tentativa nem libera outra cobrança sem
 * a confirmação do provedor.
 */
@ExtendWith(MockitoExtension.class)
class CreatePaymentUseCaseCustomerWindowTest {

    private static final String ORDER_CODE = "PM-WIN01";

    @Mock private OrderRepository orderRepository;
    @Mock private PaymentRepository paymentRepository;
    @Mock private PaymentGateway paymentGateway;
    @Mock private PaymentMapper paymentMapper;
    @Mock private PaymentReconciliationService reconciliationService;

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
    void theCustomerWindowIsExactlyFiveMinutesFromTheMomentTheChargeIsReady() {
        Instant providerExpiry = Instant.now().plus(30, ChronoUnit.MINUTES);
        givenWaitingOnlineOrder();
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc(ORDER_CODE)).thenReturn(List.of());
        givenGatewayAnswersWithExpiry(providerExpiry);

        useCase.execute(ORDER_CODE);

        Payment payment = savedPayment();
        assertThat(Duration.between(payment.getCreatedAt(), payment.getExpiresAt())).isEqualTo(Duration.ofMinutes(5));
        assertThat(payment.getExpiresAt()).isBefore(providerExpiry);
    }

    @Test
    void aChargeWhoseProviderGaveNoExpiryStillGetsTheFiveMinuteWindow() {
        givenWaitingOnlineOrder();
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc(ORDER_CODE)).thenReturn(List.of());
        givenGatewayAnswersWithExpiry(null);

        useCase.execute(ORDER_CODE);

        Payment payment = savedPayment();
        assertThat(Duration.between(payment.getCreatedAt(), payment.getExpiresAt())).isEqualTo(Duration.ofMinutes(5));
    }

    @ParameterizedTest
    @CsvSource({"30,5", "2,2", "5,5", "-1,-1"})
    void theDeadlineIsTheEarlierOfTheProviderExpiryAndTheFiveMinuteWindow(long providerMinutes, long expectedMinutes) {
        Instant readyAt = Instant.parse("2026-10-29T12:00:00Z");

        Instant deadline = CreatePaymentUseCase.customerDeadline(readyAt.plus(providerMinutes, ChronoUnit.MINUTES), readyAt);

        assertThat(deadline).isEqualTo(readyAt.plus(expectedMinutes, ChronoUnit.MINUTES));
    }

    @Test
    void withoutAProviderExpiryTheDeadlineIsTheFiveMinuteWindow() {
        Instant readyAt = Instant.parse("2026-10-29T12:00:00Z");

        assertThat(CreatePaymentUseCase.customerDeadline(null, readyAt)).isEqualTo(readyAt.plusSeconds(300));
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
        verifyNoInteractions(paymentGateway);
        verify(paymentRepository, never()).save(any(Payment.class));
        assertThat(pending.getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(pending.getEvents()).isEmpty();
    }

    @Test
    void anAttemptPastTheWindowThatReconciliationConfirmedAsEndedAllowsANewCharge() {
        Payment pending = attempt(PaymentStatus.PENDING, Instant.now().minusSeconds(1));
        Payment cancelled = attempt(PaymentStatus.CANCELLED, pending.getExpiresAt());
        givenWaitingOnlineOrder();
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc(ORDER_CODE))
                .thenReturn(List.of(pending), List.of(cancelled));
        givenGatewayAnswersWithExpiry(Instant.now().plus(30, ChronoUnit.MINUTES));

        useCase.execute(ORDER_CODE);

        verify(reconciliationService).reconcile(pending);
        verify(paymentGateway).createPayment(any(PaymentGatewayRequest.class));
        verify(paymentRepository).save(any(Payment.class));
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
        verifyNoInteractions(paymentGateway);
        verify(paymentRepository, never()).save(any(Payment.class));
    }

    @Test
    void aChargeTheProviderReturnedAlreadyExpiredIsTrackedButNeverHandedToTheCustomer() {
        Instant providerExpiry = Instant.now().minusSeconds(60);
        givenWaitingOnlineOrder();
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc(ORDER_CODE)).thenReturn(List.of());
        when(paymentGateway.createPayment(any(PaymentGatewayRequest.class)))
                .thenReturn(new PaymentGatewayResponse("ORD1", "qr-base64", "00020126pix", providerExpiry));
        when(paymentGateway.providerName()).thenReturn("SANDBOX");
        when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));

        assertThatThrownBy(() -> useCase.execute(ORDER_CODE))
                .isInstanceOf(PaymentGatewayInvalidResponseException.class);

        // A ordem existe no provedor: a tentativa é registrada ativa, com o identificador dele, para que a
        // reconciliação a cancele e confirme antes de qualquer nova cobrança.
        Payment tracked = savedPayment();
        assertThat(tracked.getProviderTransactionId()).isEqualTo("ORD1");
        assertThat(tracked.getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(tracked.getExpiresAt()).isEqualTo(providerExpiry);
        assertThat(tracked.getEvents()).isEmpty();
        verifyNoInteractions(paymentMapper);
    }

    @Test
    void aChargeThatExpiresExactlyWhenItIsReadyIsAlsoNeverHandedToTheCustomer() {
        givenWaitingOnlineOrder();
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc(ORDER_CODE)).thenReturn(List.of());
        // O vencimento é o instante da resposta; o use case marca "pronta" depois, então agora >= vencimento.
        when(paymentGateway.createPayment(any(PaymentGatewayRequest.class)))
                .thenAnswer(inv -> new PaymentGatewayResponse("ORD1", "qr-base64", "00020126pix", Instant.now()));
        when(paymentGateway.providerName()).thenReturn("SANDBOX");
        when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));

        assertThatThrownBy(() -> useCase.execute(ORDER_CODE))
                .isInstanceOf(PaymentGatewayInvalidResponseException.class);

        verify(paymentRepository).save(any(Payment.class));
        verifyNoInteractions(paymentMapper);
    }

    @Test
    void anAttemptInsideTheWindowIsReturnedWithoutBlocking() {
        Payment pending = attempt(PaymentStatus.PENDING, Instant.now().plus(3, ChronoUnit.MINUTES));
        givenWaitingOnlineOrder();
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc(ORDER_CODE)).thenReturn(List.of(pending));
        when(paymentMapper.toResponse(pending)).thenReturn(mock(PaymentResponse.class));

        assertThat(useCase.execute(ORDER_CODE)).isNotNull();

        verify(reconciliationService).reconcile(pending);
        verifyNoInteractions(paymentGateway);
    }
}