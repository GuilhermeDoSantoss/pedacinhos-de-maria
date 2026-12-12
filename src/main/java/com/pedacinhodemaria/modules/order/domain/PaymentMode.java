package com.pedacinhodemaria.modules.order.domain;

/**
 * Onde o cliente paga. AT_COUNTER: no restaurante, pela equipe, e o pedido vai direto
 * para a cozinha. ONLINE: PIX pelo aplicativo; o pedido espera em PENDING_PAYMENT até
 * o pagamento ser confirmado.
 */
public enum PaymentMode {
    AT_COUNTER,
    ONLINE
}