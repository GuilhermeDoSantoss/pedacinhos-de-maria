"use strict";
Object.defineProperty(exports, "__esModule", { value: true });
exports.signRequest = signRequest;
const crypto_1 = require("crypto");
/**
 * Gera a assinatura HMAC-SHA256 para uma tentativa de entrega ao Spring.
 * Chamada uma vez por tentativa (inclusive retries) — timestamp é sempre o
 * momento real do envio, nunca reaproveitado de uma tentativa anterior.
 * Isso é o que permite manter a tolerância de timestamp do lado Spring
 * curta (60s) mesmo que a mensagem já esteja há minutos na fila SQS (ver
 * ADR-0006): cada tentativa é uma prova de frescor nova, independente de
 * quanto tempo a mensagem já existe.
 *
 * Mesmo algoritmo e mesma canonicalização usados pelo lado Spring
 * (HmacSignatureVerifier) — "{timestamp}.{rawBody}" — mas com um secret
 * DIFERENTE do usado pela Webhook Lambda para validar o provider (ver
 * ADR-0004). Nunca compartilhar os dois secrets.
 */
function signRequest(rawBody, secret, timestampEpochSeconds) {
    return (0, crypto_1.createHmac)("sha256", secret).update(`${timestampEpochSeconds}.${rawBody}`).digest("hex");
}
//# sourceMappingURL=hmacSigner.js.map