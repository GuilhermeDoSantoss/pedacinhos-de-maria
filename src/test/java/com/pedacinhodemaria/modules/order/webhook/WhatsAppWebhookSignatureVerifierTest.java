package com.pedacinhodemaria.modules.order.webhook;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class WhatsAppWebhookSignatureVerifierTest {

    private static final byte[] SECRET = "key".getBytes(StandardCharsets.UTF_8);
    private static final byte[] BODY = "The quick brown fox jumps over the lazy dog".getBytes(StandardCharsets.UTF_8);
    /** Vetor de teste público do HMAC-SHA256 (chave "key", texto acima). */
    private static final String VALID = "sha256=f7bc83f430538424b13298e6aa6fb143ef4d59a14946175997479dbc2d1a3cd8";

    @Test
    void aCorrectSignatureOverTheOriginalBytesIsAccepted() {
        assertThat(WhatsAppWebhookSignatureVerifier.isValid(SECRET, BODY, VALID)).isTrue();
    }

    @Test
    void theHexDigitsMayBeUpperCase() {
        assertThat(WhatsAppWebhookSignatureVerifier.isValid(SECRET, BODY, "sha256=" + VALID.substring(7).toUpperCase())).isTrue();
    }

    @Test
    void aTamperedBodyIsRejectedEvenByOneByteOrByWhitespace() {
        assertThat(WhatsAppWebhookSignatureVerifier.isValid(SECRET, "The quick brown fox jumps over the lazy dog.".getBytes(StandardCharsets.UTF_8), VALID)).isFalse();
        assertThat(WhatsAppWebhookSignatureVerifier.isValid(SECRET, "The quick brown fox jumps over the lazy dog ".getBytes(StandardCharsets.UTF_8), VALID)).isFalse();
        assertThat(WhatsAppWebhookSignatureVerifier.isValid(SECRET, new byte[0], VALID)).isFalse();
    }

    @Test
    void theSignatureMustComeFromTheConfiguredSecret() {
        assertThat(WhatsAppWebhookSignatureVerifier.isValid("outra".getBytes(StandardCharsets.UTF_8), BODY, VALID)).isFalse();
        assertThat(WhatsAppWebhookSignatureVerifier.isValid(new byte[0], BODY, VALID)).as("sem segredo nada é válido").isFalse();
        assertThat(WhatsAppWebhookSignatureVerifier.isValid(null, BODY, VALID)).isFalse();
    }

    @Test
    void absentOrMalformedHeadersAreRejected() {
        String hex = VALID.substring(7);
        for (String bad : new String[]{null, "", "sha256=", "sha256=" + hex.substring(1), "sha256=" + hex + "0", hex,
                "SHA256=" + hex, "sha1=" + hex, "sha256= " + hex.substring(1), "sha256=" + hex.substring(0, 63) + "g",
                "sha256=" + "z".repeat(64), "sha256=" + hex.substring(0, 63) + "\u0663", " " + VALID, VALID + " ", "sha256=sha256=" + hex}) {
            assertThat(WhatsAppWebhookSignatureVerifier.isValid(SECRET, BODY, bad)).as("cabeçalho: " + bad).isFalse();
            assertThat(WhatsAppWebhookSignatureVerifier.isWellFormed(bad)).as("formato: " + bad).isFalse();
        }
        assertThat(WhatsAppWebhookSignatureVerifier.isWellFormed(VALID)).isTrue();
    }

    @Test
    void aNullBodyIsRejected() {
        assertThat(WhatsAppWebhookSignatureVerifier.isValid(SECRET, null, VALID)).isFalse();
    }
}
