package com.pedacinhodemaria.modules.payment.domain;

/**
 * Tipos de evento que um PaymentGateway pode reportar sobre uma tentativa de
 * pagamento — vocabulário do domínio, não do provider (o adapter real,
 * numa fase futura, traduz o vocabulário específico do provider para este
 * enum).
 */
public enum PaymentEventType {
    PROVIDER_ACCEPTED,   // provider aceitou a criação, gerou QR/referência (CREATED → PENDING)
    PAYMENT_APPROVED,    // provider confirmou o recebimento (→ PAID)
    PAYMENT_FAILED,      // rejeição definitiva
    PAYMENT_EXPIRED,     // expirou sem pagamento
    PAYMENT_CANCELLED    // cancelado (por nós ou pelo provider)
}
