package com.pedacinhodemaria.modules.payment.domain;

/**
 * Motivos pelos quais uma tentativa de pagamento só pode ser encerrada por uma pessoa. Nenhum deles é limpo
 * automaticamente e todos bloqueiam a abertura de nova cobrança para o pedido.
 */
public enum InterventionReason {

    /** O cancelamento de uma cobrança extra falhou ou o provedor a manteve pagável. */
    ORPHAN_CHARGE_CANCEL_UNCONFIRMED,

    /** Uma cobrança extra foi aprovada: o cliente pagou em duplicidade e o estorno é manual. */
    ORPHAN_CHARGE_APPROVED,

    /** O provedor devolveu, para uma cobrança extra, referência ou valor que não são os desta tentativa. */
    ORPHAN_CHARGE_MISMATCH
}
