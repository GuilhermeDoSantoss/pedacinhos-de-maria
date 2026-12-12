package com.pedacinhodemaria.modules.order.webhook;

import com.pedacinhodemaria.modules.order.domain.WhatsAppDeliveryStatus;

import java.time.Instant;
import java.util.List;

/**
 * O que interessa de um POST da Meta: eventos de status de mensagens que o restaurante enviou e pedidos de parar de
 * receber avisos. O resto do payload (perfis, conteúdo de conversas, preços) é descartado na leitura.
 *
 * @param optOutKeys           chaves de telefone (ver WhatsAppPhoneKey) de quem pediu para parar, sem repetição
 * @param unmappableOptOuts    pedidos de parar cujo remetente não traz telefone utilizável
 * @param ignored              eventos que não interessam ou vieram incompletos
 */
public record ParsedWebhook(List<StatusEvent> statuses, List<String> optOutKeys, int unmappableOptOuts, int ignored) {

    public record StatusEvent(String messageId, WhatsAppDeliveryStatus status, String orderCode, Instant eventAt,
                              String errorCode) {
    }
}
