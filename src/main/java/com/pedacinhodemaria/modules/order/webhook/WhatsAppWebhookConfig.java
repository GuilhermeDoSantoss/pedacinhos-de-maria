package com.pedacinhodemaria.modules.order.webhook;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/**
 * Configuração do webhook da Meta. Valores só por variável de ambiente:
 *   APP_WHATSAPP_APP_SECRET, APP_WHATSAPP_WEBHOOK_VERIFY_TOKEN, APP_WHATSAPP_WEBHOOK_MAX_BODY_BYTES (opcional).
 * Sem os segredos o webhook fica fechado (503); nada é inventado nem tem valor padrão.
 */
@Configuration
public class WhatsAppWebhookConfig {

    static final String URL_PATTERN = "/webhooks/whatsapp";

    @Bean
    WhatsAppWebhookSettings whatsAppWebhookSettings(
            @Value("${app.whatsapp.app-secret:}") String appSecret,
            @Value("${app.whatsapp.webhook-verify-token:}") String verifyToken,
            @Value("${app.whatsapp.webhook-max-body-bytes:" + WhatsAppWebhookSettings.DEFAULT_MAX_BODY_BYTES + "}") int maxBodyBytes) {
        return new WhatsAppWebhookSettings(appSecret, verifyToken, maxBodyBytes);
    }

    @Bean
    FilterRegistrationBean<WhatsAppWebhookFilter> whatsAppWebhookFilterRegistration(WhatsAppWebhookSettings settings) {
        FilterRegistrationBean<WhatsAppWebhookFilter> registration = new FilterRegistrationBean<>(new WhatsAppWebhookFilter(settings));
        registration.setName("whatsAppWebhookFilter");
        registration.addUrlPatterns(URL_PATTERN);
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 2);
        return registration;
    }
}
