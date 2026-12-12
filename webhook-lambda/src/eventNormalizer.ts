import { NormalizedPaymentEvent, PaymentEventType } from "./types";

/**
 * Eventos de COBRANÇA da OpenPix que viram gatilho de verificação. O evento nunca confirma nada: o Spring
 * consulta a cobrança na OpenPix (valor, estado e vínculo) antes de mudar qualquer estado.
 *
 * - CHARGE_COMPLETED_NOT_SAME_CUSTOMER_PAYER só existe para cobranças com customer, que não criamos; se
 *   chegar, é uma cobrança paga e segue como o mesmo gatilho (mesmo providerEventId: deduplica).
 * - CHARGE_CREATED não é acionável: a criação é síncrona. Eventos de transação, movimentação e disputa não
 *   são de cobrança e nunca são acionáveis.
 */
const ACTIONABLE_EVENTS: ReadonlyMap<string, PaymentEventType> = new Map([
  ["OPENPIX:CHARGE_COMPLETED", "PAYMENT_APPROVED"],
  ["OPENPIX:CHARGE_COMPLETED_NOT_SAME_CUSTOMER_PAYER", "PAYMENT_APPROVED"],
  ["OPENPIX:CHARGE_EXPIRED", "PAYMENT_EXPIRED"],
]);

/** A referência vira segmento de URL no Consumer: mesmo formato que ele exige para paymentId. */
const SAFE_REFERENCE = /^[A-Za-z0-9_-]{1,64}$/;
const SAFE_STATUS = /^[A-Z_]{1,32}$/;

export class MissingRequiredFieldError extends Error {
  constructor(public readonly field: string) {
    super(`Campo obrigatório ausente ou inválido na notificação do provider: ${field}`);
    this.name = "MissingRequiredFieldError";
  }
}

/**
 * Devolve o evento normalizado, ou null quando a notificação é autêntica mas não acionável: a Lambda
 * responde 200 sem enfileirar, para o provedor não reenviar.
 *
 * A referência é SEMPRE charge.correlationID (o paymentId que enviamos ao criar a cobrança); nunca o
 * correlationID do customer ou do payer, nem identificadores da transação PIX. Nenhum dado do comprador,
 * valor ou código PIX segue para a fila.
 */
export function normalize(raw: unknown, receivedAt: Date): NormalizedPaymentEvent | null {
  if (!isObject(raw)) throw new MissingRequiredFieldError("body");

  const event = raw.event;
  const eventType = typeof event === "string" ? ACTIONABLE_EVENTS.get(event) : undefined;
  if (typeof event !== "string" || !eventType) return null;

  const charge = raw.charge;
  if (!isObject(charge)) throw new MissingRequiredFieldError("charge");

  const reference = charge.correlationID;
  if (typeof reference !== "string" || !SAFE_REFERENCE.test(reference)) {
    throw new MissingRequiredFieldError("charge.correlationID");
  }

  const pix = isObject(raw.pix) ? raw.pix : {};
  const dates = eventType === "PAYMENT_APPROVED"
    ? [charge.paidAt, pix.time, charge.updatedAt]
    : [charge.expiresDate, charge.updatedAt];

  return {
    schemaVersion: 1,
    // Mesmo formato da reconciliação do Spring (referência da cobrança + tipo): reenvios, entregas atrasadas
    // e a própria reconciliação colapsam em DUPLICATE.
    providerEventId: `${reference}:${eventType}`,
    paymentId: reference,
    eventType,
    occurredAt: firstValidDate(dates) ?? receivedAt.toISOString(),
    provider: "OPENPIX",
    payload: {
      event,
      ...(typeof charge.status === "string" && SAFE_STATUS.test(charge.status) ? { chargeStatus: charge.status } : {}),
    },
  };
}

function isObject(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function firstValidDate(candidates: unknown[]): string | undefined {
  for (const candidate of candidates) {
    if (typeof candidate !== "string") continue;
    const date = new Date(candidate);
    if (!Number.isNaN(date.getTime())) return date.toISOString();
  }
  return undefined;
}
