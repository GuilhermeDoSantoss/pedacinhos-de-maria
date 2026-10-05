package com.pedacinhodemaria.modules.payment.gateway;

import org.springframework.http.HttpStatus;

/**
 * 409 do provider — tipicamente reuso da mesma X-Idempotency-Key com um
 * corpo diferente do original (o próprio Mercado Pago documenta esse
 * comportamento). Diferente de PaymentConcurrencyException (concorrência
 * interna no Mongo, Fase 1/2) — este 409 é sobre uma inconsistência na
 * comunicação com o provider, não entre duas escritas concorrentes no
 * nosso banco.
 */
public class PaymentGatewayConflictException extends PaymentGatewayException {

    public PaymentGatewayConflictException(String message) {
        super(message);
    }

    @Override
    public HttpStatus getHttpStatus() {
        return HttpStatus.CONFLICT;
    }
}