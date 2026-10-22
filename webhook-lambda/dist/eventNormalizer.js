"use strict";
Object.defineProperty(exports, "__esModule", { value: true });
exports.OrderIdMismatchError = exports.MissingRequiredFieldError = void 0;
exports.normalize = normalize;
class MissingRequiredFieldError extends Error {
    constructor(field) {
        super(`Campo obrigatório ausente ou inválido na notificação do provider: ${field}`);
        this.name = "MissingRequiredFieldError";
    }
}
exports.MissingRequiredFieldError = MissingRequiredFieldError;
/** O data.id do corpo difere do data.id assinado na query: possível adulteração. */
class OrderIdMismatchError extends Error {
    constructor() {
        super("data.id do corpo difere do data.id assinado da query");
        this.name = "OrderIdMismatchError";
    }
}
exports.OrderIdMismatchError = OrderIdMismatchError;
/**
 * Devolve o evento normalizado, ou null quando a notificação é legítima mas não acionável
 * (outro tipo de tópico, ou estado não terminal como action_required): a Lambda responde 200
 * sem enfileirar, para o provedor não reenviar para sempre.
 */
function normalize(raw, signedDataId) {
    if (raw.type !== "order")
        return null;
    const data = raw.data;
    const orderId = requireString(data?.id, "data.id");
    const paymentId = requireString(data?.external_reference, "data.external_reference");
    const status = requireString(data?.status, "data.status");
    const action = requireString(raw.action, "action");
    const occurredAt = toIsoDate(raw.date_created);
    if (orderId !== signedDataId)
        throw new OrderIdMismatchError();
    const eventType = toEventType(status, data?.status_detail);
    if (!eventType)
        return null;
    return {
        schemaVersion: 1,
        // Determinístico: reenvios do mesmo estado terminal da mesma order colapsam em DUPLICATE no Spring.
        providerEventId: `${orderId}:${eventType}`,
        paymentId,
        eventType,
        occurredAt,
        provider: "MERCADOPAGO",
        payload: {
            orderId,
            action,
            orderStatus: status,
            orderStatusDetail: data?.status_detail,
            providerPaymentId: data?.transactions?.payments?.[0]?.id,
            liveMode: raw.live_mode,
        },
    };
}
function toEventType(status, detail) {
    if (status === "processed" && detail === "accredited")
        return "PAYMENT_APPROVED";
    if (status === "expired" || detail === "expired")
        return "PAYMENT_EXPIRED";
    if (status === "canceled" || status === "cancelled")
        return "PAYMENT_CANCELLED";
    if (status === "failed")
        return "PAYMENT_FAILED";
    return undefined;
}
function requireString(value, field) {
    if (typeof value !== "string" || value.trim() === "")
        throw new MissingRequiredFieldError(field);
    return value;
}
function toIsoDate(value) {
    const date = typeof value === "string" ? new Date(value) : undefined;
    if (!date || Number.isNaN(date.getTime()))
        throw new MissingRequiredFieldError("date_created");
    return date.toISOString();
}
//# sourceMappingURL=eventNormalizer.js.map