package com.pedacinhodemaria.modules.payment.dto;

import com.pedacinhodemaria.modules.payment.domain.PaymentEventType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.time.Instant;
import java.util.Map;

/**
 * Corpo do POST /internal/payments/{paymentId}/events, enviado pela
 * Consumer Lambda. paymentId NÃO aparece aqui — vem só na URL (ver
 * InternalPaymentEventController), para não correr o risco de o valor do
 * path e o valor do corpo divergirem.
 *
 * eventType aceita o enum PaymentEventType completo, incluindo
 * PROVIDER_ACCEPTED — não há necessidade de rejeitar esse valor
 * explicitamente aqui: se ele chegar (o que não deveria acontecer, dado
 * que a criação de pagamento é síncrona — ver ADR sobre o caso CREATED),
 * Payment.apply() já trata isso como transição sem efeito
 * (IGNORED_OUT_OF_ORDER), porque um Payment criado como PENDING nunca
 * aceita outra vez uma transição para PENDING. Duplicar essa validação
 * aqui seria reimplementar uma regra que o domínio já garante.
 *
 * orderCode e payload são só para correlação/auditoria em log — nunca
 * lidos pela lógica de negócio (ver InternalPaymentEventController).
 */
public record PaymentEventRequest(

        @NotBlank(message = "providerEventId é obrigatório")
        String providerEventId,

        @NotNull(message = "eventType é obrigatório")
        PaymentEventType eventType,

        @NotNull(message = "occurredAt é obrigatório")
        Instant occurredAt,

        @NotBlank(message = "provider é obrigatório")
        String provider,

        String orderCode,

        Map<String, Object> payload
) {
}