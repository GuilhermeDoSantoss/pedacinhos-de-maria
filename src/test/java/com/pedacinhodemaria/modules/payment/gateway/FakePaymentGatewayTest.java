package com.pedacinhodemaria.modules.payment.gateway;

import com.pedacinhodemaria.modules.payment.domain.PaymentEventType;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FakePaymentGatewayTest {

    private final FakePaymentGateway gateway = new FakePaymentGateway();

    private PaymentGatewayResponse createCharge() {
        return gateway.createPayment(new PaymentGatewayRequest("p1", new BigDecimal("30.90")));
    }

    @Test
    void aNewChargeIsPendingWithTheReferenceAndAmountItWasCreatedWith() {
        PaymentGatewayResponse charge = createCharge();

        PaymentGatewayStatus status = gateway.fetchPayment(charge.providerTransactionId());

        assertThat(status.state()).isEqualTo(PaymentEventType.PROVIDER_ACCEPTED);
        assertThat(status.externalReference()).isEqualTo("p1");
        assertThat(status.amount()).isEqualByComparingTo("30.90");
        assertThat(status.currency()).isEqualTo("BRL");
    }

    @Test
    void theDefaultNeverApprovesSoAForgottenDeployCannotReleaseUnpaidOrders() {
        PaymentGatewayResponse charge = createCharge();

        assertThat(gateway.fetchPayment(charge.providerTransactionId()).state())
                .isEqualTo(PaymentEventType.PROVIDER_ACCEPTED);
    }

    @Test
    void approvesOnlyAfterTheConfiguredDemoDelay() throws InterruptedException {
        ReflectionTestUtils.setField(gateway, "approveAfterSeconds", 1L);
        PaymentGatewayResponse charge = createCharge();

        assertThat(gateway.fetchPayment(charge.providerTransactionId()).state()).isEqualTo(PaymentEventType.PROVIDER_ACCEPTED);
        Thread.sleep(1_100);
        assertThat(gateway.fetchPayment(charge.providerTransactionId()).state()).isEqualTo(PaymentEventType.PAYMENT_APPROVED);
    }

    @Test
    void anUnknownChargeIsRejected() {
        assertThatThrownBy(() -> gateway.fetchPayment("FAKE-desconhecida"))
                .isInstanceOf(PaymentGatewayInvalidResponseException.class);
    }
}