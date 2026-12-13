package com.pedacinhodemaria.modules.order.domain;

/**
 * Situação da notificação manual de "pedido pronto" por WhatsApp.
 *
 * ACCEPTED significa apenas que a API do WhatsApp aceitou a mensagem para envio; não
 * comprova entrega nem leitura (isso exigiria o webhook de status da Meta).
 */
public enum ReadyNotificationState {
    /** Tentativa reservada e em andamento. */
    SENDING,
    /** A API aceitou a mensagem. Novas tentativas ficam bloqueadas. */
    ACCEPTED,
    /** A API recusou a mensagem. Pode ser tentada de novo. */
    REJECTED,
    /** Resultado não confirmado (timeout, 5xx, resposta ilegível). A mensagem pode ter saído. */
    UNKNOWN
}
