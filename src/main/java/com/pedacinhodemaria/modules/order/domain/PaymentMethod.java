package com.pedacinhodemaria.modules.order.domain;

/**
 * Forma de pagamento escolhida pelo cliente. Em pedidos AT_COUNTER é apenas um registro
 * informativo exibido no ticket da cozinha (ex.: para o caixa saber se precisa gerar
 * troco): o pagamento acontece no balcão, fora do sistema. Em pedidos ONLINE só PIX é aceito.
 */
public enum PaymentMethod {
    CASH,
    PIX,
    CREDIT_CARD,
    DEBIT_CARD
}
