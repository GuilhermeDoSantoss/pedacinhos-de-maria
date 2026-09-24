"use strict";
Object.defineProperty(exports, "__esModule", { value: true });
exports.MissingRequiredFieldError = exports.UnsupportedPaymentStatusError = void 0;
exports.normalize = normalize;
const STATUS_TO_EVENT_TYPE = {
    approved: "PAYMENT_APPROVED",
    failed: "PAYMENT_FAILED",
    expired: "PAYMENT_EXPIRED",
    cancelled: "PAYMENT_CANCELLED",
};
class UnsupportedPaymentStatusError extends Error {
    constructor(status) {
        super(`Status de pagamento não suportado pelo contrato interno: ${status}`);
        this.name = "UnsupportedPaymentStatusError";
    }
}
exports.UnsupportedPaymentStatusError = UnsupportedPaymentStatusError;
class MissingRequiredFieldError extends Error {
    constructor(field) {
        super(`Campo obrigatório ausente no payload do provider: ${field}`);
        this.name = "MissingRequiredFieldError";
    }
}
exports.MissingRequiredFieldError = MissingRequiredFieldError;
function normalize(raw) {
    requireField(raw.event_id, "event_id");
    requireField(raw.external_reference, "external_reference");
    requireField(raw.status, "status");
    requireField(raw.occurred_at, "occurred_at");
    requireField(raw.provider, "provider");
    const eventType = STATUS_TO_EVENT_TYPE[raw.status];
    if (!eventType) {
        throw new UnsupportedPaymentStatusError(raw.status);
    }
    return {
        schemaVersion: 1,
        providerEventId: raw.event_id,
        paymentId: raw.external_reference,
        orderCode: raw.order_code,
        eventType,
        occurredAt: raw.occurred_at,
        provider: raw.provider,
        payload: raw,
    };
}
function requireField(value, field) {
    if (value === undefined || value === null || value === "") {
        throw new MissingRequiredFieldError(field);
    }
}
//# sourceMappingURL=eventNormalizer.js.map