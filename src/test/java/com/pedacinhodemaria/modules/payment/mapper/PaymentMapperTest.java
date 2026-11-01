package com.pedacinhodemaria.modules.payment.mapper;

import com.pedacinhodemaria.modules.order.domain.PaymentMethod;
import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.domain.PaymentStatus;
import com.pedacinhodemaria.modules.payment.dto.PaymentResponse;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class PaymentMapperTest {

    private static final Instant RESERVED = Instant.parse("2026-10-31T12:00:00Z");
    private static final Instant READY = Instant.parse("2026-10-31T12:00:03Z");

    private final PaymentMapper mapper = new PaymentMapper() { };

    @Test
    void theCustomerSeesTheMomentTheChargeWasReadyAsCreationTimeSoTheWindowIsUnchanged() {
        Payment payment = Payment.builder().paymentId("p1").orderCode("PM-ONL01").paymentMethod(PaymentMethod.PIX)
                .amount(new BigDecimal("30.90")).status(PaymentStatus.PENDING).qrCode("qr").copyPaste("copy")
                .createdAt(RESERVED).readyAt(READY).expiresAt(READY.plusSeconds(300)).build();

        PaymentResponse response = mapper.toResponse(payment);

        assertThat(response.createdAt()).isEqualTo(READY);
        assertThat(response.expiresAt()).isEqualTo(READY.plusSeconds(300));
        assertThat(response.paymentId()).isEqualTo("p1");
        assertThat(response.status()).isEqualTo(PaymentStatus.PENDING);
        assertThat(response.copyPaste()).isEqualTo("copy");
    }

    @Test
    void anAttemptWithoutReadyAtKeepsItsOwnCreatedAt() {
        Payment legacy = Payment.builder().paymentId("p0").status(PaymentStatus.PAID).createdAt(RESERVED).build();

        assertThat(mapper.toResponse(legacy).createdAt()).isEqualTo(RESERVED);
    }

    @Test
    void aNullPaymentMapsToNull() {
        assertThat(mapper.toResponse(null)).isNull();
    }
}
