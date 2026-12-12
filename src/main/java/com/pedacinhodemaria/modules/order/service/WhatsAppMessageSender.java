package com.pedacinhodemaria.modules.order.service;

/**
 * Port da integração de WhatsApp. O restaurante inicia a conversa (o cliente não escreveu antes), então o
 * único envio permitido pela Meta é o de um TEMPLATE aprovado; texto livre só vale dentro da janela de
 * 24 h aberta por uma mensagem do cliente. Por isso o port expõe a notificação de negócio, e não "enviar texto".
 *
 * O retorno é o identificador atribuído pelo provedor à mensagem ACEITA. Aceita não significa entregue nem
 * lida: isso só chega pelo webhook de status da Meta. Falhas nunca são engolidas: a recusa do provedor lança
 * WhatsAppMessageRejectedException e um resultado não confirmado lança WhatsAppResultUnknownException.
 */
public interface WhatsAppMessageSender {

    /**
     * Avisa que o pedido está pronto para retirada.
     *
     * @param phoneNumber  só dígitos, no formato nacional (DDD + número)
     * @param customerName nome a exibir na mensagem (primeiro nome); vazio vira um tratamento neutro
     * @param orderCode    código do pedido, também enviado como dado opaco para correlacionar o webhook de status
     */
    String sendOrderReady(String phoneNumber, String customerName, String orderCode);

    /** false quando o envio está desativado neste ambiente: o use case recusa antes de tocar no banco. */
    default boolean isEnabled() {
        return true;
    }
}
