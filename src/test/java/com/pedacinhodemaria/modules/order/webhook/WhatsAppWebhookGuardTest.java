package com.pedacinhodemaria.modules.order.webhook;

import com.pedacinhodemaria.modules.order.webhook.WhatsAppWebhookGuard.Decision;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class WhatsAppWebhookGuardTest {

    private static final String SECRET = "segredo-do-app-de-teste";
    private static final byte[] BODY = "{\"object\":\"whatsapp_business_account\"}".getBytes(StandardCharsets.UTF_8);

    private static WhatsAppWebhookSettings configured() {
        return new WhatsAppWebhookSettings(SECRET, "token-de-verificacao", 2_048);
    }

    private static String sign(byte[] body) {
        StringBuilder hex = new StringBuilder("sha256=");
        for (byte b : WhatsAppWebhookSignatureVerifier.hmac(SECRET.getBytes(StandardCharsets.UTF_8), body)) {
            hex.append(String.format("%02x", b));
        }
        return hex.toString();
    }

    /** Falha se alguém tentar ler o corpo: prova que a recusa aconteceu antes de gastar memória. */
    private static final class UnreadableStream extends InputStream {
        boolean touched;

        @Override
        public int read() throws IOException {
            touched = true;
            throw new IOException("o corpo não devia ser lido");
        }
    }

    @Test
    void aValidSignatureLetsTheExactOriginalBytesThrough() throws Exception {
        WhatsAppWebhookGuard.Result result = WhatsAppWebhookGuard.inspect(configured(), sign(BODY), BODY.length, new ByteArrayInputStream(BODY));

        assertThat(result.decision()).isEqualTo(Decision.PROCEED);
        assertThat(result.body()).isEqualTo(BODY);
    }

    @Test
    void withoutTheAppSecretEverythingIsRefusedBeforeReadingTheBody() throws Exception {
        UnreadableStream stream = new UnreadableStream();

        WhatsAppWebhookGuard.Result result = WhatsAppWebhookGuard.inspect(new WhatsAppWebhookSettings("", "token", 2_048), sign(BODY), BODY.length, stream);

        assertThat(result.decision()).isEqualTo(Decision.NOT_CONFIGURED);
        assertThat(result.body()).isNull();
        assertThat(stream.touched).isFalse();
    }

    @Test
    void aMissingOrMalformedSignatureIsRefusedBeforeReadingTheBody() throws Exception {
        for (String header : new String[]{null, "", "sha256=abc", "md5=" + "a".repeat(64)}) {
            UnreadableStream stream = new UnreadableStream();

            WhatsAppWebhookGuard.Result result = WhatsAppWebhookGuard.inspect(configured(), header, BODY.length, stream);

            assertThat(result.decision()).as("cabeçalho: " + header).isEqualTo(Decision.SIGNATURE_INVALID);
            assertThat(stream.touched).isFalse();
        }
    }

    @Test
    void aDeclaredLengthAboveTheLimitIsRefusedWithoutReadingTheBody() throws Exception {
        UnreadableStream stream = new UnreadableStream();

        WhatsAppWebhookGuard.Result result = WhatsAppWebhookGuard.inspect(configured(), sign(BODY), 2_049, stream);

        assertThat(result.decision()).isEqualTo(Decision.TOO_LARGE);
        assertThat(stream.touched).isFalse();
    }

    @Test
    void aBodyAboveTheLimitWithoutADeclaredLengthIsStoppedWhileReading() throws Exception {
        byte[] huge = new byte[10_000_000];
        CountingStream stream = new CountingStream(huge);

        WhatsAppWebhookGuard.Result result = WhatsAppWebhookGuard.inspect(configured(), sign(huge), -1, stream);

        assertThat(result.decision()).isEqualTo(Decision.TOO_LARGE);
        assertThat(stream.consumed).as("nunca lê muito além do limite").isLessThanOrEqualTo(2_048 + 1 + 8_192);
    }

    @Test
    void aBodyExactlyAtTheLimitIsAccepted() throws Exception {
        byte[] atLimit = new byte[2_048];

        assertThat(WhatsAppWebhookGuard.inspect(configured(), sign(atLimit), atLimit.length, new ByteArrayInputStream(atLimit)).decision())
                .isEqualTo(Decision.PROCEED);
    }

    @Test
    void anIncorrectSignatureOrATamperedBodyIsRefused() throws Exception {
        String signatureOfAnotherBody = sign("{\"outro\":true}".getBytes(StandardCharsets.UTF_8));

        assertThat(WhatsAppWebhookGuard.inspect(configured(), signatureOfAnotherBody, BODY.length, new ByteArrayInputStream(BODY)).decision())
                .isEqualTo(Decision.SIGNATURE_INVALID);
        byte[] tampered = BODY.clone();
        tampered[5] ^= 1;
        assertThat(WhatsAppWebhookGuard.inspect(configured(), sign(BODY), tampered.length, new ByteArrayInputStream(tampered)).decision())
                .isEqualTo(Decision.SIGNATURE_INVALID);
    }

    @Test
    void anEmptyBodyOnlyPassesWithItsOwnValidSignature() throws Exception {
        assertThat(WhatsAppWebhookGuard.inspect(configured(), sign(new byte[0]), 0, new ByteArrayInputStream(new byte[0])).decision())
                .isEqualTo(Decision.PROCEED);
        assertThat(WhatsAppWebhookGuard.inspect(configured(), sign(BODY), 0, new ByteArrayInputStream(new byte[0])).decision())
                .isEqualTo(Decision.SIGNATURE_INVALID);
    }

    private static final class CountingStream extends InputStream {
        private final byte[] data;
        int consumed;

        CountingStream(byte[] data) {
            this.data = data;
        }

        @Override
        public int read() {
            return consumed < data.length ? data[consumed++] & 0xff : -1;
        }

        @Override
        public int read(byte[] target, int offset, int length) {
            if (consumed >= data.length) {
                return -1;
            }
            int n = Math.min(length, Math.min(8_192, data.length - consumed));
            System.arraycopy(data, consumed, target, offset, n);
            consumed += n;
            return n;
        }
    }
}
