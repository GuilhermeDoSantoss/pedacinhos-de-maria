package com.pedacinhodemaria.modules.payment.domain;

/**
 * Resultado de Payment.apply(event) — a camada de aplicação usa isto para
 * decidir o que fazer a seguir (ex.: só disparar confirmação de Order
 * quando o status final for PAID, em uma fase futura de integração), sem
 * reimplementar nenhuma regra de transição fora do domínio.
 */
public enum ApplyEventResult {
    /** Evento novo, transição válida, estado do Payment mudou. */
    APPLIED,

    /** Evento já havia sido processado antes (mesmo providerEventId) — no-op seguro. */
    DUPLICATE,

    /** Evento estruturalmente válido mas fora de ordem (ex.: PENDING chegando depois de PAID) — descartado. */
    IGNORED_OUT_OF_ORDER,

    /**
     * PAYMENT_APPROVED chegando quando o Payment já está num estado final
     * diferente de PAID (FAILED/EXPIRED/CANCELLED) — o dinheiro é um fato
     * externo que não pode ser ignorado, então o Payment MUDA para PAID
     * mesmo assim, mas fica marcado para revisão humana (reviewRequired).
     */
    ANOMALY
}
