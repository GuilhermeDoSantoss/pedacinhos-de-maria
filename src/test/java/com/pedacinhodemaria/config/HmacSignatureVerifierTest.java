package com.pedacinhodemaria.config;

import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;

class HmacSignatureVerifierTest {

    private static final String SECRET = "test-secret-do-endpoint-interno";

    private final HmacSignatureVerifier verifier = new HmacSignatureVerifier(SECRET);

    @Test
    void aceitaAssinaturaValidaDentroDaToleranciaDeTimestamp() throws Exception {
        byte[] body = "{\"providerEventId\":\"evt-1\"}".getBytes(StandardCharsets.UTF_8);
        long timestamp = Instant.now().getEpochSecond();
        String signature = sign(body, timestamp);

        assertThat(verifier.isValid(body, timestamp, signature)).isTrue();
    }

    @Test
    void rejeitaAssinaturaCalculadaComSecretDiferente() throws Exception {
        byte[] body = "{\"providerEventId\":\"evt-1\"}".getBytes(StandardCharsets.UTF_8);
        long timestamp = Instant.now().getEpochSecond();
        String signatureComSecretErrado = sign(body, timestamp, "outro-secret-qualquer");

        assertThat(verifier.isValid(body, timestamp, signatureComSecretErrado)).isFalse();
    }

    @Test
    void rejeitaQuandoCorpoFoiAlteradoAposAssinatura() throws Exception {
        byte[] bodyOriginal = "{\"providerEventId\":\"evt-1\"}".getBytes(StandardCharsets.UTF_8);
        long timestamp = Instant.now().getEpochSecond();
        String signature = sign(bodyOriginal, timestamp);

        byte[] bodyAdulterado = "{\"providerEventId\":\"evt-2\"}".getBytes(StandardCharsets.UTF_8);

        assertThat(verifier.isValid(bodyAdulterado, timestamp, signature)).isFalse();
    }

    @Test
    void rejeitaTimestampMuitoAntigo() throws Exception {
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        long timestampAntigo = Instant.now().minusSeconds(120).getEpochSecond();
        String signature = sign(body, timestampAntigo);

        assertThat(verifier.isValid(body, timestampAntigo, signature)).isFalse();
    }

    @Test
    void rejeitaTimestampMuitoNoFuturo() throws Exception {
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        long timestampFuturo = Instant.now().plusSeconds(120).getEpochSecond();
        String signature = sign(body, timestampFuturo);

        assertThat(verifier.isValid(body, timestampFuturo, signature)).isFalse();
    }

    @Test
    void aceitaNoLimiteDaToleranciaDeSessentaSegundos() throws Exception {
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        long timestampNoLimite = Instant.now().minusSeconds(59).getEpochSecond();
        String signature = sign(body, timestampNoLimite);

        assertThat(verifier.isValid(body, timestampNoLimite, signature)).isTrue();
    }

    @Test
    void rejeitaAssinaturaNulaOuVazia() {
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        long timestamp = Instant.now().getEpochSecond();

        assertThat(verifier.isValid(body, timestamp, null)).isFalse();
        assertThat(verifier.isValid(body, timestamp, "")).isFalse();
    }

    private String sign(byte[] body, long timestamp) throws Exception {
        return sign(body, timestamp, SECRET);
    }

    private String sign(byte[] body, long timestamp, String secret) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        mac.update((timestamp + ".").getBytes(StandardCharsets.UTF_8));
        byte[] result = mac.doFinal(body);
        return HexFormat.of().formatHex(result);
    }
}