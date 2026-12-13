package com.pedacinhodemaria.modules.order.webhook;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.regex.Pattern;

/**
 * Handshake de inscrição do webhook (GET): a Meta envia hub.mode=subscribe, hub.verify_token e hub.challenge, e espera
 * receber o challenge de volta. Só prova que o endereço é nosso; NÃO é a assinatura HMAC dos eventos.
 * O token é comparado em tempo constante e o challenge só é devolvido se tiver um formato seguro.
 */
public final class WhatsAppWebhookVerification {

    public enum Outcome {
        OK,
        NOT_CONFIGURED,
        REJECTED
    }

    public record Result(Outcome outcome, String challenge) {
    }

    private static final Pattern SAFE_CHALLENGE = Pattern.compile("[A-Za-z0-9_.-]{1,200}");

    private WhatsAppWebhookVerification() {
    }

    public static Result verify(WhatsAppWebhookSettings settings, String mode, String token, String challenge) {
        if (!settings.verificationConfigured()) {
            return new Result(Outcome.NOT_CONFIGURED, null);
        }
        boolean tokenMatches = token != null && constantTimeEquals(settings.verifyToken(), token);
        boolean valid = tokenMatches && "subscribe".equals(mode) && challenge != null
                && SAFE_CHALLENGE.matcher(challenge).matches();
        return valid ? new Result(Outcome.OK, challenge) : new Result(Outcome.REJECTED, null);
    }

    /** Compara os hashes (tamanho fixo), para o tempo não revelar o tamanho nem o conteúdo do token. */
    private static boolean constantTimeEquals(String expected, String provided) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] a = digest.digest(expected.getBytes(StandardCharsets.UTF_8));
            byte[] b = digest.digest(provided.getBytes(StandardCharsets.UTF_8));
            return MessageDigest.isEqual(a, b);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 indisponível", ex);
        }
    }
}
