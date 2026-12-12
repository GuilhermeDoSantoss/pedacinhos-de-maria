package com.pedacinhodemaria.modules.order.webhook;

import java.nio.charset.StandardCharsets;

/**
 * Configuração do webhook da Meta, só por variável de ambiente (APP_WHATSAPP_APP_SECRET,
 * APP_WHATSAPP_WEBHOOK_VERIFY_TOKEN e, opcionalmente, APP_WHATSAPP_WEBHOOK_MAX_BODY_BYTES). Sem valor padrão inseguro:
 * ausente significa "não configurado", e o webhook recusa tudo (fail-closed) em vez de aceitar.
 *
 * O app secret (assina os eventos) e o verify token (só prova o endereço na inscrição) são segredos diferentes e
 * não podem ser iguais. As mensagens de erro nomeiam a propriedade e nunca o valor.
 */
public final class WhatsAppWebhookSettings {

    public static final int DEFAULT_MAX_BODY_BYTES = 1_048_576;
    static final int MIN_MAX_BODY_BYTES = 1_024;
    static final int MAX_MAX_BODY_BYTES = 4_194_304;

    private final byte[] appSecret;
    private final String verifyToken;
    private final int maxBodyBytes;

    public WhatsAppWebhookSettings(String appSecret, String verifyToken, int maxBodyBytes) {
        String secret = appSecret == null ? "" : appSecret;
        String token = verifyToken == null ? "" : verifyToken;
        if (containsWhitespace(secret) || containsWhitespace(token)) {
            throw new IllegalStateException("app.whatsapp.app-secret e app.whatsapp.webhook-verify-token não podem conter espaços");
        }
        if (!secret.isEmpty() && secret.equals(token)) {
            throw new IllegalStateException("app.whatsapp.app-secret e app.whatsapp.webhook-verify-token devem ser diferentes");
        }
        if (maxBodyBytes < MIN_MAX_BODY_BYTES || maxBodyBytes > MAX_MAX_BODY_BYTES) {
            throw new IllegalStateException("app.whatsapp.webhook-max-body-bytes fora do intervalo permitido");
        }
        this.appSecret = secret.getBytes(StandardCharsets.UTF_8);
        this.verifyToken = token;
        this.maxBodyBytes = maxBodyBytes;
    }

    /** true se há app secret: só então eventos POST podem ser validados. */
    public boolean signatureConfigured() {
        return appSecret.length > 0;
    }

    /** true se há verify token: só então a inscrição (GET) pode ser confirmada. */
    public boolean verificationConfigured() {
        return !verifyToken.isEmpty();
    }

    byte[] appSecretBytes() {
        return appSecret.clone();
    }

    String verifyToken() {
        return verifyToken;
    }

    public int maxBodyBytes() {
        return maxBodyBytes;
    }

    private static boolean containsWhitespace(String value) {
        return value.chars().anyMatch(Character::isWhitespace);
    }
}
