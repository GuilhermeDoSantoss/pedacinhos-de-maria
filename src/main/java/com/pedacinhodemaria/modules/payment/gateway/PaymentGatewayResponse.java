package com.pedacinhodemaria.modules.payment.gateway;

import java.time.Instant;

/** qrCode/copyPaste ficam null para métodos que não usam PIX — a Fase 1 só exercita o caminho PIX via gateway sandbox. */
public record PaymentGatewayResponse(String providerTransactionId, String qrCode, String copyPaste, Instant expiresAt) {
}
