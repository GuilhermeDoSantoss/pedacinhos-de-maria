package com.pedacinhodemaria.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;

/**
 * Verifica a assinatura HMAC-SHA256 do salto Consumer Lambda → Spring (ver
 * contrato aprovado da Fase 2). Este secret é INDEPENDENTE do secret usado
 * pela Webhook Lambda para validar o provider — nunca compartilhar os dois
 * (ver ADR-0004).
 *
 * Assinatura: HMAC-SHA256(secret, "{timestamp}.{rawBody}"), hex-encoded.
 * O rawBody precisa ser exatamente os bytes recebidos, antes de qualquer
 * reserialização — ver CachedBodyHttpServletRequest e HmacAuthenticationFilter.
 *
 * Tolerância de timestamp: 60 segundos. A Consumer Lambda gera um timestamp
 * novo a cada tentativa de entrega (inclusive retries), então esta janela só
 * precisa cobrir latência de rede + clock skew — não o tempo total de vida
 * da mensagem na fila SQS (que pode chegar a minutos, ver ADR-0006).
 */
@Component
public class HmacSignatureVerifier {

    private static final long TOLERANCE_SECONDS = 60;
    private static final String ALGORITHM = "HmacSHA256";

    private final byte[] secretBytes;

    public HmacSignatureVerifier(@Value("${app.internal.payment-events-hmac-secret}") String secret) {
        this.secretBytes = secret.getBytes(StandardCharsets.UTF_8);
    }

    /**
     * @param rawBody              bytes exatos do corpo da requisição, como recebidos
     * @param timestampEpochSeconds valor do header X-Timestamp
     * @param providedSignatureHex valor do header X-Signature (hex)
     */
    public boolean isValid(byte[] rawBody, long timestampEpochSeconds, String providedSignatureHex) {
        if (providedSignatureHex == null || providedSignatureHex.isBlank()) {
            return false;
        }

        long nowSeconds = Instant.now().getEpochSecond();
        if (Math.abs(nowSeconds - timestampEpochSeconds) > TOLERANCE_SECONDS) {
            return false;
        }

        String expectedHex = sign(rawBody, timestampEpochSeconds);

        // Comparação em tempo constante — nunca String.equals()/Arrays.equals()
        // para comparar assinaturas (evita timing attack).
        return MessageDigest.isEqual(
                expectedHex.getBytes(StandardCharsets.UTF_8),
                providedSignatureHex.getBytes(StandardCharsets.UTF_8));
    }

    private String sign(byte[] rawBody, long timestampEpochSeconds) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(secretBytes, ALGORITHM));

            byte[] prefix = (timestampEpochSeconds + ".").getBytes(StandardCharsets.UTF_8);
            mac.update(prefix);
            byte[] signatureBytes = mac.doFinal(rawBody);

            return HexFormat.of().formatHex(signatureBytes);
        } catch (GeneralSecurityException ex) {
            // HmacSHA256 é um algoritmo padrão do JDK — só falharia aqui por
            // um problema de configuração do provider de segurança da JVM,
            // não por entrada do usuário. Não faz sentido tentar "recuperar"
            // disso silenciosamente.
            throw new IllegalStateException("Falha ao calcular assinatura HMAC", ex);
        }
    }
}