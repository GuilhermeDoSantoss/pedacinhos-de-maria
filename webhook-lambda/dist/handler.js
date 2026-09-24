"use strict";
Object.defineProperty(exports, "__esModule", { value: true });
exports.handler = handler;
const signatureVerifier_1 = require("./signatureVerifier");
const eventNormalizer_1 = require("./eventNormalizer");
const sqsPublisher_1 = require("./sqsPublisher");
/**
 * Responsabilidade única desta Lambda: autenticar o webhook, normalizar
 * para o contrato interno, publicar na SQS, responder rápido. NUNCA:
 * acessar Mongo, conhecer Payment/Order, decidir validade de negócio,
 * falar com WebSocket (ver ADR-0003 — regra financeira fica só no Spring).
 *
 * Tipo de retorno explícito como APIGatewayProxyStructuredResultV2 (não o
 * union APIGatewayProxyResultV2, que também aceita `string`) — este handler
 * sempre devolve um objeto estruturado com statusCode, nunca uma string.
 */
async function handler(event) {
    const queueUrl = process.env.PAYMENT_EVENTS_QUEUE_URL;
    const providerWebhookSecret = process.env.PROVIDER_WEBHOOK_SECRET;
    if (!queueUrl || !providerWebhookSecret) {
        console.error("WEBHOOK_MISCONFIGURED missing_env_var");
        return { statusCode: 500, body: "Configuração ausente" };
    }
    const rawBody = event.body ?? "";
    const headers = normalizeHeaderKeys(event.headers ?? {});
    const isAuthentic = (0, signatureVerifier_1.verifyProviderSignature)({
        rawBody,
        timestampHeader: headers["x-timestamp"],
        signatureHeader: headers["x-signature"],
        secret: providerWebhookSecret,
    });
    if (!isAuthentic) {
        console.warn("WEBHOOK_REJECTED reason=invalid_signature_or_timestamp");
        return { statusCode: 401, body: "Assinatura inválida" };
    }
    let raw;
    try {
        raw = JSON.parse(rawBody);
    }
    catch {
        console.warn("WEBHOOK_REJECTED reason=malformed_json");
        return { statusCode: 400, body: "Payload inválido" };
    }
    try {
        const normalized = (0, eventNormalizer_1.normalize)(raw);
        await (0, sqsPublisher_1.publishPaymentEvent)(queueUrl, normalized);
        console.info(`WEBHOOK_ACCEPTED providerEventId=${normalized.providerEventId} eventType=${normalized.eventType} paymentId=${normalized.paymentId}`);
        return { statusCode: 200, body: "OK" };
    }
    catch (err) {
        if (err instanceof eventNormalizer_1.UnsupportedPaymentStatusError || err instanceof eventNormalizer_1.MissingRequiredFieldError) {
            console.warn(`WEBHOOK_REJECTED reason=${err.message}`);
            return { statusCode: 400, body: "Payload não suportado" };
        }
        console.error("WEBHOOK_PUBLISH_FAILURE", err);
        // Falha ao publicar na SQS é um problema nosso (AWS), não do provider —
        // 500 sinaliza ao provider que ele pode reenviar o webhook mais tarde,
        // o que é seguro: o próprio evento (event_id) garante idempotência na
        // ponta final, mesmo se o provider reenviar por conta deste erro.
        return { statusCode: 500, body: "Falha ao processar webhook" };
    }
}
function normalizeHeaderKeys(headers) {
    const normalized = {};
    for (const [key, value] of Object.entries(headers)) {
        normalized[key.toLowerCase()] = value;
    }
    return normalized;
}
//# sourceMappingURL=handler.js.map