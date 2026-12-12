package com.pedacinhodemaria.modules.order.service;

import com.pedacinhodemaria.shared.exception.WhatsAppDisabledException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Implementação usada quando app.whatsapp.enabled não é "true" (o padrão). Nenhuma configuração do provedor
 * é exigida e nenhuma chamada de rede é feita: o envio só existe quando alguém o liga explicitamente.
 */
@Component
@ConditionalOnProperty(prefix = "app.whatsapp", name = "enabled", havingValue = "false", matchIfMissing = true)
public class DisabledWhatsAppMessageSender implements WhatsAppMessageSender {

    @Override
    public boolean isEnabled() {
        return false;
    }

    @Override
    public String sendOrderReady(String phoneNumber, String customerName, String orderCode) {
        throw new WhatsAppDisabledException();
    }
}
