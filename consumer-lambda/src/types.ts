export type PaymentEventType =
  | "PAYMENT_APPROVED"
  | "PAYMENT_FAILED"
  | "PAYMENT_EXPIRED"
  | "PAYMENT_CANCELLED";

/**
 * Mesmo formato produzido pela Webhook Lambda (webhook-lambda/src/types.ts)
 * — duplicado aqui de propósito. As duas Lambdas são unidades de deploy
 * independentes nesta fase, sem infraestrutura de pacote compartilhado
 * ainda; duplicar esta INTERFACE (não regra de negócio) é uma escolha
 * consciente para não introduzir uma dependência de monorepo/pacote
 * privado só para dois arquivos de tipos. Se o número de Lambdas crescer,
 * vale revisitar.
 */
export interface NormalizedPaymentEvent {
  schemaVersion: 1;
  providerEventId: string;
  paymentId: string;
  orderCode?: string;
  eventType: PaymentEventType;
  occurredAt: string;
  provider: string;
  payload?: Record<string, unknown>;
}