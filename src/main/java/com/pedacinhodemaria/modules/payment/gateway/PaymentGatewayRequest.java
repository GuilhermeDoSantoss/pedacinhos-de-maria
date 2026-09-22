package com.pedacinhodemaria.modules.payment.gateway;

import java.math.BigDecimal;

/** paymentId é a referência que o gateway deve usar como idempotency key/txid junto ao provider, quando suportado. */
public record PaymentGatewayRequest(String paymentId, BigDecimal amount) {
}
