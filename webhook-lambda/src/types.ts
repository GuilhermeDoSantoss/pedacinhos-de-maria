export type PaymentEventType =
  | "PAYMENT_APPROVED"
  | "PAYMENT_FAILED"
  | "PAYMENT_EXPIRED"
  | "PAYMENT_CANCELLED";

/**
 * Contrato interno normalizado, publicado na SQS e consumido pela Consumer
 * Lambda. PROVIDER_ACCEPTED não faz parte deste contrato — decisão
 * aprovada (Opção A do caso CREATED): a criação de pagamento é síncrona,
 * então esse evento nunca é esperado vindo de um webhook real (ver
 * docs/adr/0001... no repositório do backend).
 */
export interface NormalizedPaymentEvent {
  schemaVersion: 1;
  providerEventId: string;
  paymentId: string;
  orderCode?: string;
  eventType: PaymentEventType;
  occurredAt: string; // ISO-8601 UTC
  provider: string;
  payload?: Record<string, unknown>;
}