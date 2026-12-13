package com.pedacinhodemaria.modules.order.service;

import com.pedacinhodemaria.modules.order.domain.WhatsAppDeliveryStatus;

import java.time.Duration;
import java.time.Instant;

/** Registro do acompanhamento de entrega informado pelo webhook. Nunca toca no pedido nem no estado do envio. */
public interface DeliveryStatusStore {

    enum Result {
        /** Evento gravado. */
        APPLIED,
        /** Mensagem conhecida, mas o evento é repetido ou atrasado (já há status igual ou mais avançado). */
        DUPLICATE_OR_STALE,
        /** Nenhuma tentativa conhecida tem este id de mensagem (outro sistema, tentativa anterior ou pedido removido). */
        UNKNOWN_MESSAGE,
        /** A tentativa atual ainda está sendo gravada (id da mensagem ainda não persistido): vale tentar de novo depois. */
        PENDING_ATTEMPT
    }

    /**
     * Aplica o evento SOMENTE se o id da mensagem for o da tentativa atual do pedido e o status tiver rank maior
     * que o registrado. Atômico: eventos concorrentes ou fora de ordem convergem para o status mais avançado.
     *
     * @param pendingWindow quanto tempo uma reserva em envio sem id gravado ainda é considerada "em gravação"
     */
    Result apply(String orderCode, String providerMessageId, WhatsAppDeliveryStatus status, Instant eventAt,
                 String errorCode, Instant now, Duration pendingWindow);
}
