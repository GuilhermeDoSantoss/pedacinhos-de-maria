package com.pedacinhodemaria.modules.order.webhook;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;

/**
 * Valida o cabeçalho X-Hub-Signature-256 da Meta: "sha256=" seguido do HMAC-SHA256, em hexadecimal, dos BYTES
 * ORIGINAIS do corpo, calculado com o app secret. Roda antes de qualquer leitura do JSON (um corpo reserializado
 * mudaria os bytes e a assinatura). A comparação é em tempo constante.
 */
public final class WhatsAppWebhookSignatureVerifier {

    private static final String PREFIX = "sha256=";
    private static final int HEX_LENGTH = 64;

    private WhatsAppWebhookSignatureVerifier() {
    }

    /** true se o cabeçalho tem exatamente o formato sha256=<64 dígitos hexadecimais>. */
    public static boolean isWellFormed(String header) {
        if (header == null || header.length() != PREFIX.length() + HEX_LENGTH || !header.startsWith(PREFIX)) {
            return false;
        }
        for (int i = PREFIX.length(); i < header.length(); i++) {
            if (Character.digit(header.charAt(i), 16) < 0 || header.charAt(i) > 'f') {
                return false;
            }
        }
        return true;
    }

    public static boolean isValid(byte[] appSecret, byte[] body, String header) {
        if (appSecret == null || appSecret.length == 0 || body == null || !isWellFormed(header)) {
            return false;
        }
        byte[] provided = fromHex(header.substring(PREFIX.length()));
        return MessageDigest.isEqual(hmac(appSecret, body), provided);
    }

    static byte[] hmac(byte[] secret, byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return mac.doFinal(body);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("HMAC-SHA256 indisponível", ex);
        }
    }

    private static byte[] fromHex(String hex) {
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) ((Character.digit(hex.charAt(2 * i), 16) << 4) | Character.digit(hex.charAt(2 * i + 1), 16));
        }
        return out;
    }
}
