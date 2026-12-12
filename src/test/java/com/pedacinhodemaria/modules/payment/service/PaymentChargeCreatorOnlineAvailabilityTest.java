package com.pedacinhodemaria.modules.payment.service;

import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.domain.PaymentMode;
import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.domain.PaymentStatus;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGateway;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayRequest;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayResponse;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayUnavailableException;
import com.pedacinhodemaria.modules.payment.support.InMemoryPaymentReservationRepository;
import com.pedacinhodemaria.modules.payment.support.MutableClock;
import com.pedacinhodemaria.shared.exception.PaymentNotAllowedException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Com o pagamento online indisponível, nada que possa criar uma cobrança externa é executado: nenhuma reserva
 * nova, nenhuma posse de reserva existente e nenhuma chamada ao provedor. Reservas já concluídas continuam
 * acessíveis.
 */
@ExtendWith(MockitoExtension.class)
class PaymentChargeCreatorOnlineAvailabilityTest {

    private static final Instant T0 = Instant.parse("2026-10-31T12:00:00Z");

    @Mock private PaymentGateway gateway;
    private final AtomicBoolean online = new AtomicBoolean(true);
    private MutableClock clock;
    private InMemoryPaymentReservationRepository repo;
    private PaymentChargeCreator creator;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(T0);
        repo = new InMemoryPaymentReservationRepository();
        lenient().when(gateway.providerName()).thenReturn("SANDBOX");
        creator = new PaymentChargeCreator(repo, gateway, new OrphanChargeNeutralizer(gateway, repo, clock),
                new PaymentCreationPolicy(Duration.ofSeconds(45), Duration.ZERO), clock, online::get);
    }

    private static Order orderWithTotal(String total) {
        return Order.builder().orderCode("PM-A1001").paymentMode(PaymentMode.ONLINE)
                .status(OrderStatus.PENDING_PAYMENT).totalPrice(total == null ? null : new BigDecimal(total)).build();
    }

    private PaymentGatewayResponse response(String chargeId) {
        return new PaymentGatewayResponse(chargeId, "qr-" + chargeId, "copy-" + chargeId,
                clock.instant().plus(Duration.ofMinutes(30)));
    }

    @Test
    void withTheOnlinePaymentAvailableTheChargeIsReservedAndCreatedWithTheFrozenAmount() {
        when(gateway.createPayment(any(PaymentGatewayRequest.class))).thenReturn(response("ORD-1"));

        Payment payment = creator.createNew(orderWithTotal("30.90"));

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(payment.getProviderTransactionId()).isEqualTo("ORD-1");
        ArgumentCaptor<PaymentGatewayRequest> request = ArgumentCaptor.forClass(PaymentGatewayRequest.class);
        verify(gateway).createPayment(request.capture());
        assertThat(request.getValue().amount()).isEqualByComparingTo("30.90");
        assertThat(request.getValue().paymentId()).isEqualTo(payment.getPaymentId());
        assertThat(repo.all()).hasSize(1);
    }

    @Test
    void withTheOnlinePaymentUnavailableANewChargeIsRefusedBeforeAnyReservationOrProviderCall() {
        online.set(false);

        assertThatThrownBy(() -> creator.createNew(orderWithTotal("30.90")))
                .isInstanceOf(PaymentNotAllowedException.class)
                .hasMessage(PaymentChargeCreator.ONLINE_UNAVAILABLE_MESSAGE);

        assertThat(repo.all()).isEmpty();
        verifyNoInteractions(gateway);
    }

    @Test
    void withTheOnlinePaymentUnavailableAnUnresolvedReservationIsNotResumedAgainstTheProvider() {
        when(gateway.createPayment(any(PaymentGatewayRequest.class)))
                .thenThrow(new PaymentGatewayUnavailableException("timeout"));
        assertThatThrownBy(() -> creator.createNew(orderWithTotal("30.90")))
                .isInstanceOf(PaymentGatewayUnavailableException.class);
        Payment unresolved = repo.all().get(0);
        assertThat(unresolved.isReservationUnresolved()).isTrue();

        online.set(false);
        assertThatThrownBy(() -> creator.resume(unresolved))
                .isInstanceOf(PaymentNotAllowedException.class)
                .hasMessage(PaymentChargeCreator.ONLINE_UNAVAILABLE_MESSAGE);

        verify(gateway, times(1)).createPayment(any(PaymentGatewayRequest.class));
        Payment afterwards = repo.all().get(0);
        assertThat(afterwards.getCreationClaimToken()).isNull();
        assertThat(afterwards.isReservationUnresolved()).isTrue();
    }

    @Test
    void withTheOnlinePaymentUnavailableAChargeThatAlreadyExistsIsStillReturned() {
        when(gateway.createPayment(any(PaymentGatewayRequest.class))).thenReturn(response("ORD-1"));
        Payment created = creator.createNew(orderWithTotal("30.90"));

        online.set(false);
        Payment resumed = creator.resume(created);

        assertThat(resumed.getPaymentId()).isEqualTo(created.getPaymentId());
        assertThat(resumed.getProviderTransactionId()).isEqualTo("ORD-1");
        verify(gateway, times(1)).createPayment(any(PaymentGatewayRequest.class));
    }

    @Test
    void anAmountThatCannotBeChargedNeverBecomesAReservation() {
        for (String total : new String[]{null, "0", "0.00", "-1.00", "30.905", "12.3456"}) {
            assertThatThrownBy(() -> creator.createNew(orderWithTotal(total)))
                    .as("total=%s", total)
                    .isInstanceOf(PaymentNotAllowedException.class)
                    .hasMessage(PaymentChargeCreator.AMOUNT_NOT_CHARGEABLE_MESSAGE);
        }
        assertThat(repo.all()).isEmpty();
        verifyNoInteractions(gateway);
    }

    private Payment unresolvedReservationWith(String paymentId, String amount) {
        Payment reservation = Payment.reserve(paymentId, "PM-" + paymentId, amount == null ? null : new BigDecimal(amount),
                "SANDBOX", T0);
        repo.reserve(reservation);
        return repo.findByPaymentId(paymentId).orElseThrow();
    }

    @Test
    void resumingAReservationWithAFrozenAmountThatCannotBeChargedNeverReachesTheProvider() {
        String[] frozen = {null, "0", "0.00", "-10.00", "30.905", "12.3456"};
        for (int i = 0; i < frozen.length; i++) {
            Payment reservation = unresolvedReservationWith("pay-" + i, frozen[i]);

            assertThatThrownBy(() -> creator.resume(reservation))
                    .as("valor congelado=%s", frozen[i])
                    .isInstanceOf(PaymentNotAllowedException.class)
                    .hasMessage(PaymentChargeCreator.AMOUNT_NOT_CHARGEABLE_MESSAGE);

            Payment untouched = repo.findByPaymentId("pay-" + i).orElseThrow();
            assertThat(untouched.getCreationClaimToken()).as("sem posse assumida").isNull();
            assertThat(untouched.isReservationUnresolved()).isTrue();
        }
        verifyNoInteractions(gateway);
    }

    @Test
    void resumingAReservationWithAValidFrozenAmountCallsTheProviderWithThatAmountAndTheSameKey() {
        when(gateway.createPayment(any(PaymentGatewayRequest.class))).thenReturn(response("ORD-9"));
        Payment reservation = unresolvedReservationWith("pay-9", "42.50");

        Payment resumed = creator.resume(reservation);

        ArgumentCaptor<PaymentGatewayRequest> request = ArgumentCaptor.forClass(PaymentGatewayRequest.class);
        verify(gateway).createPayment(request.capture());
        assertThat(request.getValue().paymentId()).isEqualTo("pay-9");
        assertThat(request.getValue().amount()).isEqualByComparingTo("42.50");
        assertThat(resumed.getProviderTransactionId()).isEqualTo("ORD-9");
        assertThat(repo.all()).hasSize(1);
    }

    @Test
    void theAvailabilityIsCheckedBeforeTheFrozenAmountWhenResuming() {
        online.set(false);
        Payment reservation = unresolvedReservationWith("pay-8", "0");

        assertThatThrownBy(() -> creator.resume(reservation))
                .isInstanceOf(PaymentNotAllowedException.class)
                .hasMessage(PaymentChargeCreator.ONLINE_UNAVAILABLE_MESSAGE);
        verifyNoInteractions(gateway);
    }

    @Test
    void amountsWithUpToTwoDecimalPlacesAreCharged() {
        when(gateway.createPayment(any(PaymentGatewayRequest.class))).thenReturn(response("ORD-1"));
        String[] totals = {"0.01", "30.9", "31", "1000", "30.90"};
        ArgumentCaptor<PaymentGatewayRequest> request = ArgumentCaptor.forClass(PaymentGatewayRequest.class);

        for (int i = 0; i < totals.length; i++) {
            InMemoryPaymentReservationRepository freshRepo = new InMemoryPaymentReservationRepository();
            PaymentChargeCreator fresh = new PaymentChargeCreator(freshRepo, gateway,
                    new OrphanChargeNeutralizer(gateway, freshRepo, clock),
                    new PaymentCreationPolicy(Duration.ofSeconds(45), Duration.ZERO), clock, online::get);
            fresh.createNew(orderWithTotal(totals[i]));
            assertThat(freshRepo.all()).hasSize(1);
        }
        verify(gateway, times(totals.length)).createPayment(request.capture());
        for (int i = 0; i < totals.length; i++) {
            assertThat(request.getAllValues().get(i).amount()).isEqualByComparingTo(totals[i]);
        }
    }
}
