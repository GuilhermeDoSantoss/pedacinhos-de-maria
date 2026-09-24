package com.pedacinhodemaria.modules.payment.dto;

import com.pedacinhodemaria.modules.payment.domain.ApplyEventResult;

/**
 * Resposta do POST /internal/payments/{paymentId}/events.
 *
 * `result` é exatamente um valor de ApplyEventResult — inclusive DUPLICATE
 * e IGNORED_OUT_OF_ORDER, que NÃO são erros, são resultados de negócio
 * válidos (idempotência funcionando como esperado). Por isso este DTO só é
 * usado em respostas 200 — nenhum desses quatro valores gera um status
 * HTTP diferente de OK (ver contrato aprovado).
 */
public record PaymentEventResponse(String paymentId, ApplyEventResult result) {
}