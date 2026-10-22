import { NormalizedPaymentEvent, PaymentEventType } from "./types";

const VALID_EVENT_TYPES: readonly PaymentEventType[] = [
  "PAYMENT_APPROVED",
  "PAYMENT_FAILED",
  "PAYMENT_EXPIRED",
  "PAYMENT_CANCELLED",
];

/** paymentId vira um segmento de URL: só caracteres seguros, sem "/", "?", "#", "." nem "%". */
const SAFE_PAYMENT_ID = /^[A-Za-z0-9_-]{1,64}$/;

export class InvalidEventContractError extends Error {
  constructor(reason: string) {
    super(`Mensagem SQS não atende ao contrato interno: ${reason}`);
    this.name = "InvalidEventContractError";
  }
}

/**
 * Valida em runtime o contrato de NormalizedPaymentEvent recebido da SQS.
 * `JSON.parse` sozinho só garante JSON sintaticamente válido — nunca que o
 * objeto resultante tem a forma esperada (`as NormalizedPaymentEvent` é
 * apenas uma anotação de tipo do TypeScript, apagada em runtime, e não
 * protege contra um payload malformado chegando à chamada HTTP para o
 * Spring, inclusive com paymentId ausente virando a string literal
 * "undefined" na URL).
 *
 * Sem biblioteca de schema (zod/ajv/etc.): o contrato tem 7 campos,
 * estável, checagens manuais são suficientes e mais fáceis de auditar
 * linha a linha do que justificar uma dependência nova só para isto.
 */
export function validateNormalizedPaymentEvent(value: unknown): NormalizedPaymentEvent {
  if (typeof value !== "object" || value === null) {
    throw new InvalidEventContractError("corpo da mensagem não é um objeto");
  }

  const candidate = value as Record<string, unknown>;

  if (candidate.schemaVersion !== 1) {
    throw new InvalidEventContractError(`schemaVersion não suportada: ${String(candidate.schemaVersion)}`);
  }

  requireNonEmptyString(candidate.providerEventId, "providerEventId");
  requireNonEmptyString(candidate.paymentId, "paymentId");
  if (!SAFE_PAYMENT_ID.test(candidate.paymentId as string)) {
    throw new InvalidEventContractError("paymentId com formato inválido");
  }
  requireNonEmptyString(candidate.provider, "provider");
  requireNonEmptyString(candidate.occurredAt, "occurredAt");

  if (Number.isNaN(Date.parse(candidate.occurredAt as string))) {
    throw new InvalidEventContractError(`occurredAt não é uma data válida: ${String(candidate.occurredAt)}`);
  }

  if (
    typeof candidate.eventType !== "string" ||
    !VALID_EVENT_TYPES.includes(candidate.eventType as PaymentEventType)
  ) {
    throw new InvalidEventContractError(`eventType inválido: ${String(candidate.eventType)}`);
  }

  if (candidate.orderCode !== undefined && typeof candidate.orderCode !== "string") {
    throw new InvalidEventContractError("orderCode, quando presente, deve ser string");
  }

  if (
    candidate.payload !== undefined &&
    (typeof candidate.payload !== "object" || candidate.payload === null || Array.isArray(candidate.payload))
  ) {
    throw new InvalidEventContractError("payload, quando presente, deve ser um objeto");
  }

  return candidate as unknown as NormalizedPaymentEvent;
}

function requireNonEmptyString(value: unknown, field: string): void {
  if (typeof value !== "string" || value.trim().length === 0) {
    throw new InvalidEventContractError(`${field} ausente ou vazio`);
  }
}
