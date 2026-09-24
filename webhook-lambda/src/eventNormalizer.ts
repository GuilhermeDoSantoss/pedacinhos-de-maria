import { NormalizedPaymentEvent, PaymentEventType } from "./types";

/**
 * Formato de fixture usado nesta fase, na ausência de um provider real
 * integrado (ver contrato aprovado — Fase 2 não faz a integração
 * definitiva). O adapter real, na Fase 3, substitui só esta função por
 * outra que entenda o payload nativo do provider escolhido; nada além dela
 * precisa mudar (handler.ts, signatureVerifier.ts e sqsPublisher.ts
 * continuam iguais).
 *
 * external_reference é o pressuposto central deste contrato: assume que o
 * provider ecoa de volta, no webhook, a mesma referência que enviamos na
 * criação do pagamento (PaymentGatewayRequest.paymentId, do lado Spring).
 * Se o provider real escolhido não suportar isso, este contrato precisa
 * ser revisto na Fase 3 — não é resolvível com fixtures simulados agora.
 */
export interface RawProviderPayload {
  event_id: string;
  external_reference: string;
  order_code?: string;
  status: string;
  occurred_at: string;
  provider: string;
  [key: string]: unknown;
}

const STATUS_TO_EVENT_TYPE: Record<string, PaymentEventType> = {
  approved: "PAYMENT_APPROVED",
  failed: "PAYMENT_FAILED",
  expired: "PAYMENT_EXPIRED",
  cancelled: "PAYMENT_CANCELLED",
};

export class UnsupportedPaymentStatusError extends Error {
  constructor(status: string) {
    super(`Status de pagamento não suportado pelo contrato interno: ${status}`);
    this.name = "UnsupportedPaymentStatusError";
  }
}

export class MissingRequiredFieldError extends Error {
  constructor(field: string) {
    super(`Campo obrigatório ausente no payload do provider: ${field}`);
    this.name = "MissingRequiredFieldError";
  }
}

export function normalize(raw: RawProviderPayload): NormalizedPaymentEvent {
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

function requireField(value: unknown, field: string): void {
  if (value === undefined || value === null || value === "") {
    throw new MissingRequiredFieldError(field);
  }
}