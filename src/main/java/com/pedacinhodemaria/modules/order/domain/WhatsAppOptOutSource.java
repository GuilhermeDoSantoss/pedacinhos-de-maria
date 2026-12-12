package com.pedacinhodemaria.modules.order.domain;

/** Como a revogação chegou ao sistema. */
public enum WhatsAppOptOutSource {
    /** Funcionário da cozinha ou dona registrou, autenticado, a pedido do cliente. */
    STAFF,
    /** O próprio cliente respondeu no WhatsApp pedindo para parar (webhook assinado pela Meta). */
    CUSTOMER_REPLY
}
