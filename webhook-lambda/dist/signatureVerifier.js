"use strict";
Object.defineProperty(exports, "__esModule", { value: true });
exports.verifyProviderSignature = verifyProviderSignature;
const crypto_1 = require("crypto");
/**
 * Verifica a assinatura do provider sobre o corpo bruto do webhook e a
 * frescor do timestamp reportado.
 *
 * O algoritmo exato de assinatura de um provider real será definido na
 * Fase 3, quando o provider for escolhido — esta implementação usa o mesmo
 * esquema de referência (HMAC-SHA256 sobre "timestamp.body") adotado
 * internamente para o salto Consumer→Spring, servindo de placeholder
 * testável nesta fase (fixtures simulados, sem provider real integrado
 * ainda — ver contrato aprovado). Trocar isto por um verificador
 * específico do provider real é uma mudança isolada nesta função, sem
 * tocar em normalização, publicação SQS ou no resto do sistema.
 *
 * Tolerância de 5 minutos: bem mais larga que a usada no salto
 * Consumer→Spring (60s), porque aqui não controlamos quando o provider
 * gera o timestamp nem a latência da rede pública até nós — 5 minutos é um
 * valor inicial de referência comum em webhooks de pagamento (ex.: Stripe
 * usa o mesmo valor), a recalibrar com a documentação do provider real na
 * Fase 3.
 */
const TOLERANCE_SECONDS = 300;
function verifyProviderSignature(input) {
    const { rawBody, timestampHeader, signatureHeader, secret } = input;
    if (!timestampHeader || !signatureHeader) {
        return false;
    }
    const timestamp = Number(timestampHeader);
    if (!Number.isFinite(timestamp)) {
        return false;
    }
    const nowSeconds = Math.floor(Date.now() / 1000);
    if (Math.abs(nowSeconds - timestamp) > TOLERANCE_SECONDS) {
        return false;
    }
    const expectedHex = (0, crypto_1.createHmac)("sha256", secret)
        .update(`${timestamp}.${rawBody}`)
        .digest("hex");
    const expectedBuffer = Buffer.from(expectedHex, "utf8");
    const providedBuffer = Buffer.from(signatureHeader, "utf8");
    // Comprimentos diferentes -> timingSafeEqual lançaria erro; tratado
    // explicitamente como "não confere", nunca deixado propagar como exceção.
    if (expectedBuffer.length !== providedBuffer.length) {
        return false;
    }
    return (0, crypto_1.timingSafeEqual)(expectedBuffer, providedBuffer);
}
//# sourceMappingURL=signatureVerifier.js.map