package com.pedacinhodemaria.modules.payment.gateway;

import java.time.Instant;

/** qrCode/copyPaste ficam null para métodos que não usam PIX. */
public record PaymentGatewayResponse(String providerTransactionId, String qrCode, String copyPaste, Instant expiresAt) {
}
