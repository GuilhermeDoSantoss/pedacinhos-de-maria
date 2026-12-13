package com.pedacinhodemaria.modules.payment.gateway;

import java.time.Instant;

/**
 * providerTransactionId: id da order no provider (nunca o paymentId interno).
 * copyPaste: texto "copia e cola" do PIX. qrCode: imagem do QR em base64, sem
 * prefixo data: (pode ser null se o provider não a enviar). expiresAt: instante
 * de expiração informado pelo provider. qrCode/copyPaste ficam null para
 * métodos que não usam PIX.
 *
 * FakePaymentGateway ainda devolve o mesmo texto nos dois campos.
 */
public record PaymentGatewayResponse(String providerTransactionId, String qrCode, String copyPaste, Instant expiresAt,
                                     String checkoutUrl) {

    /** Provedores que devolvem o código PIX direto, sem redirecionamento. */
    public PaymentGatewayResponse(String providerTransactionId, String qrCode, String copyPaste, Instant expiresAt) {
        this(providerTransactionId, qrCode, copyPaste, expiresAt, null);
    }
}
