"use strict";
Object.defineProperty(exports, "__esModule", { value: true });
exports.handler = handler;
const signatureVerifier_1 = require("./signatureVerifier");
const eventNormalizer_1 = require("./eventNormalizer");
const sqsPublisher_1 = require("./sqsPublisher");
const DEFAULT_TOLERANCE_SECONDS = 300;
/**
 * Autentica o webhook do Mercado Pago, normaliza para o contrato interno, publica na SQS e responde
 * rápido (o provedor espera 200/201 em até 22 s e reenvia a cada 15 min). NUNCA acessa Mongo, conhece
 * Payment/Order, decide validade de negócio ou fala com WebSocket (ADR-0003).
 *
 * Respostas: 200 = publicado na SQS ou legítimo sem ação; 401 = assinatura inválida ou data.id adulterado;
 * 400 = corpo ilegível/incompleto (reenvio não ajuda, fica visível no painel do provedor); 500 = falha nossa
 * (SQS/configuração), o provedor reenvia depois.
 */
async function handler(event) {
    const queueUrl = process.env.PAYMENT_EVENTS_QUEUE_URL;
    const secret = process.env.PROVIDER_WEBHOOK_SECRET;
    if (!queueUrl || !secret) {
        console.error("WEBHOOK_MISCONFIGURED missing_env_var");
        return { statusCode: 500, body: "Configuração ausente" };
    }
    const headers = normalizeHeaderKeys(event.headers ?? {});
    const dataId = event.queryStringParameters?.["data.id"];
    const retry = headers["x-retry"] ?? "0";
    const signature = (0, signatureVerifier_1.verifyMercadoPagoSignature)({
        signatureHeader: headers["x-signature"],
        requestIdHeader: headers["x-request-id"],
        dataId,
        secret,
        toleranceSeconds: readToleranceSeconds(),
    });
    if (signature !== "VALID") {
        console.warn(`WEBHOOK_REJECTED reason=invalid_signature detail=${signature} retry=${retry}`);
        return { statusCode: 401, body: "Assinatura inválida" };
    }
    let raw;
    try {
        raw = JSON.parse(readBody(event));
    }
    catch {
        console.warn(`WEBHOOK_REJECTED reason=malformed_json retry=${retry}`);
        return { statusCode: 400, body: "Payload inválido" };
    }
    try {
        const normalized = (0, eventNormalizer_1.normalize)(raw, dataId);
        if (!normalized) {
            console.info(`WEBHOOK_IGNORED reason=not_actionable type=${raw.type} status=${raw.data?.status} detail=${raw.data?.status_detail}`);
            return { statusCode: 200, body: "OK" };
        }
        await (0, sqsPublisher_1.publishPaymentEvent)(queueUrl, normalized);
        console.info(`WEBHOOK_ACCEPTED providerEventId=${normalized.providerEventId} eventType=${normalized.eventType} paymentId=${normalized.paymentId} retry=${retry}`);
        return { statusCode: 200, body: "OK" };
    }
    catch (err) {
        if (err instanceof eventNormalizer_1.OrderIdMismatchError) {
            console.warn("WEBHOOK_REJECTED reason=order_id_mismatch");
            return { statusCode: 401, body: "Assinatura inválida" };
        }
        if (err instanceof eventNormalizer_1.MissingRequiredFieldError) {
            console.warn(`WEBHOOK_REJECTED reason=${err.message}`);
            return { statusCode: 400, body: "Payload não suportado" };
        }
        // Falha ao publicar na SQS é nossa: 500 faz o provedor reenviar, e o reenvio é idempotente
        // porque o providerEventId é determinístico (ADR-0001/0002).
        console.error("WEBHOOK_PUBLISH_FAILURE", err);
        return { statusCode: 500, body: "Falha ao processar webhook" };
    }
}
function readBody(event) {
    const body = event.body ?? "";
    return event.isBase64Encoded ? Buffer.from(body, "base64").toString("utf8") : body;
}
function readToleranceSeconds() {
    const configured = Number(process.env.WEBHOOK_TIMESTAMP_TOLERANCE_SECONDS);
    return Number.isFinite(configured) && configured > 0 ? configured : DEFAULT_TOLERANCE_SECONDS;
}
function normalizeHeaderKeys(headers) {
    const normalized = {};
    for (const [key, value] of Object.entries(headers)) {
        normalized[key.toLowerCase()] = value;
    }
    return normalized;
}
//# sourceMappingURL=handler.js.map