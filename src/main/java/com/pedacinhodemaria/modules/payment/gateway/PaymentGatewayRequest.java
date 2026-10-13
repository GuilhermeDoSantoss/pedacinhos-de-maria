package com.pedacinhodemaria.modules.payment.gateway;

import java.math.BigDecimal;

/**
 * paymentId é a referência que o gateway deve usar como idempotency key/txid
 * junto ao provider, quando suportado.
 *
 * payer é opcional: o sistema ainda não coleta dados do pagador (decisão de
 * produto em aberto), então CreatePaymentUseCase não o preenche. Hoje só o
 * smoke test do sandbox o informa.
 */
public record PaymentGatewayRequest(String paymentId, BigDecimal amount, Payer payer) {

    public PaymentGatewayRequest(String paymentId, BigDecimal amount) {
        this(paymentId, amount, null);
    }

    public record Payer(String email, String firstName) {
    }
}
