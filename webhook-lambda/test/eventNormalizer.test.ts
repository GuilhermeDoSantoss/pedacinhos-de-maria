import { normalize, MercadoPagoOrderNotification, MissingRequiredFieldError, OrderIdMismatchError } from "../src/eventNormalizer";

const ORDER_ID = "ORD01M28P44G5FG8RJPM579EH56FV";
const PAYMENT_ID = "5c1e9e2a-6b3e-4b9b-9c3a-1a2b3c4d5e6f";

function notification(overrides: Record<string, unknown> = {}, data: Record<string, unknown> = {}): MercadoPagoOrderNotification {
  return {
    action: "order.processed",
    type: "order",
    date_created: "2026-09-11T16:52:02.736053815Z",
    live_mode: false,
    data: {
      id: ORDER_ID,
      external_reference: PAYMENT_ID,
      status: "processed",
      status_detail: "accredited",
      transactions: { payments: [{ id: "PAY01M28P44GDSD4JYTSK5SYZT6BH" }] },
      ...data,
    },
    ...overrides,
  } as MercadoPagoOrderNotification;
}

describe("normalize", () => {
  it("normaliza processed/accredited para PAYMENT_APPROVED com o payload mínimo", () => {
    expect(normalize(notification(), ORDER_ID)).toEqual({
      schemaVersion: 1,
      providerEventId: `${ORDER_ID}:PAYMENT_APPROVED`,
      paymentId: PAYMENT_ID,
      eventType: "PAYMENT_APPROVED",
      occurredAt: "2026-09-11T16:52:02.736Z",
      provider: "MERCADOPAGO",
      payload: {
        orderId: ORDER_ID,
        action: "order.processed",
        orderStatus: "processed",
        orderStatusDetail: "accredited",
        providerPaymentId: "PAY01M28P44GDSD4JYTSK5SYZT6BH",
        liveMode: false,
      },
    });
  });

  it.each([
    ["canceled", "expired", "PAYMENT_EXPIRED"],
    ["failed", "expired", "PAYMENT_EXPIRED"],
    ["expired", undefined, "PAYMENT_EXPIRED"],
    ["canceled", "canceled_by_user", "PAYMENT_CANCELLED"],
    ["cancelled", undefined, "PAYMENT_CANCELLED"],
    ["failed", "rejected", "PAYMENT_FAILED"],
  ])("normaliza %s/%s para %s", (status, detail, expected) => {
    expect(normalize(notification({}, { status, status_detail: detail }), ORDER_ID)?.eventType).toBe(expected);
  });

  it.each([
    ["action_required", "waiting_transfer"],
    ["created", undefined],
    ["processing", undefined],
    ["processed", "partially_refunded"],
    ["refunded", undefined],
  ])("devolve null (não acionável) para %s/%s", (status, detail) => {
    expect(normalize(notification({}, { status, status_detail: detail }), ORDER_ID)).toBeNull();
  });

  it("devolve null para tópicos que não são order", () => {
    expect(normalize(notification({ type: "payment" }), ORDER_ID)).toBeNull();
  });

  it("gera o mesmo providerEventId para reenvios do mesmo estado terminal", () => {
    const first = normalize(notification({ action: "order.processed" }), ORDER_ID);
    const resend = normalize(notification({ action: "order.updated" }), ORDER_ID);
    expect(first?.providerEventId).toBe(resend?.providerEventId);
  });

  it("lança OrderIdMismatchError quando o data.id do corpo difere do assinado", () => {
    expect(() => normalize(notification(), "ORD01OUTRA")).toThrow(OrderIdMismatchError);
  });

  it.each(["id", "external_reference", "status"])("lança MissingRequiredFieldError sem data.%s", (field) => {
    expect(() => normalize(notification({}, { [field]: undefined }), ORDER_ID)).toThrow(MissingRequiredFieldError);
  });

  it.each([["action"], ["date_created"]])("lança MissingRequiredFieldError sem %s", (field) => {
    expect(() => normalize(notification({ [field]: undefined }), ORDER_ID)).toThrow(MissingRequiredFieldError);
  });

  it("lança MissingRequiredFieldError para date_created inválida", () => {
    expect(() => normalize(notification({ date_created: "não é data" }), ORDER_ID)).toThrow(MissingRequiredFieldError);
  });

  it("não copia o corpo bruto da notificação para o payload", () => {
    const payload = normalize(notification({ user_id: "123", extra: "x" }, { items: [{ title: "x" }] }), ORDER_ID)?.payload;
    expect(Object.keys(payload ?? {}).sort()).toEqual(
      ["action", "liveMode", "orderId", "orderStatus", "orderStatusDetail", "providerPaymentId"]
    );
  });
});
