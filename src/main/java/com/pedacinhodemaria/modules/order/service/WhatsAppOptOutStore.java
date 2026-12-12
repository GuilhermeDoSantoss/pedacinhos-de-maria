package com.pedacinhodemaria.modules.order.service;

import com.pedacinhodemaria.modules.order.domain.WhatsAppOptOutSource;

import java.time.Instant;

/**
 * Registro de telefones que NÃO devem receber avisos por WhatsApp. Vale para o número (todos os pedidos), não
 * para um pedido só, e sobrevive à expiração dos pedidos. Consultado antes de qualquer envio; um erro de leitura
 * nunca é tratado como "pode enviar".
 */
public interface WhatsAppOptOutStore {

    /** @param phoneKey chave de WhatsAppPhoneKey */
    boolean isOptedOut(String phoneKey);

    /**
     * Registra a revogação. Idempotente: se o número já constava, a primeira evidência é mantida.
     *
     * @param recordedBy identificação de quem registrou (funcionário autenticado); nulo quando o cliente pediu pelo WhatsApp
     * @param orderCode  pedido que originou o registro, quando houver
     */
    void optOut(String phoneKey, Instant at, WhatsAppOptOutSource source, String recordedBy, String orderCode);
}
