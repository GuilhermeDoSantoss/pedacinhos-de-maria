package com.pedacinhodemaria.modules.payment.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

/**
 * Registro embutido de um evento recebido do gateway, guardado dentro do
 * próprio documento Payment (ver ADR na classe Payment sobre por que não
 * existe uma collection separada nesta fase).
 *
 * providerEventId é a chave de deduplicação: se o provider não fornecer um
 * id de evento nativo, o adapter responsável (fase futura) deriva um
 * identificador determinístico (ex.: hash de providerTransactionId + type +
 * timestamp do provider) antes de chegar aqui — este objeto sempre espera
 * já receber essa chave pronta.
 */
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PaymentEvent {

    private String providerEventId;

    private PaymentEventType type;

    /** Instante em que o PROVIDER reporta que o evento ocorreu — pode ser anterior a receivedAt. */
    private Instant occurredAt;

    /** Instante em que ESTE sistema recebeu/processou o evento. */
    private Instant receivedAt;
}
