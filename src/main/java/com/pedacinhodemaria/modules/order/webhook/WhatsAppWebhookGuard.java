package com.pedacinhodemaria.modules.order.webhook;

import java.io.IOException;
import java.io.InputStream;

/**
 * Decide, sem depender de servlet, se um POST do webhook pode seguir. Ordem pensada para gastar o mínimo antes de
 * autenticar: configuração, formato do cabeçalho de assinatura, tamanho declarado, leitura LIMITADA do corpo e, por
 * último, o HMAC sobre os bytes lidos. Nada do corpo é interpretado aqui.
 */
public final class WhatsAppWebhookGuard {

    public enum Decision {
        PROCEED,
        /** Sem app secret: o webhook recusa tudo. */
        NOT_CONFIGURED,
        /** Assinatura ausente, malformada ou incorreta. */
        SIGNATURE_INVALID,
        /** Corpo acima do limite. */
        TOO_LARGE
    }

    /** @param body bytes originais; só preenchido quando a decisão é PROCEED */
    public record Result(Decision decision, byte[] body) {
        static Result of(Decision decision) {
            return new Result(decision, null);
        }
    }

    private WhatsAppWebhookGuard() {
    }

    public static Result inspect(WhatsAppWebhookSettings settings, String signatureHeader, long declaredLength,
                                 InputStream bodyStream) throws IOException {
        if (!settings.signatureConfigured()) {
            return Result.of(Decision.NOT_CONFIGURED);
        }
        if (!WhatsAppWebhookSignatureVerifier.isWellFormed(signatureHeader)) {
            return Result.of(Decision.SIGNATURE_INVALID);
        }
        int max = settings.maxBodyBytes();
        if (declaredLength > max) {
            return Result.of(Decision.TOO_LARGE);
        }
        byte[] body = bodyStream.readNBytes(max + 1);
        if (body.length > max) {
            return Result.of(Decision.TOO_LARGE);
        }
        if (!WhatsAppWebhookSignatureVerifier.isValid(settings.appSecretBytes(), body, signatureHeader)) {
            return Result.of(Decision.SIGNATURE_INVALID);
        }
        return new Result(Decision.PROCEED, body);
    }
}
