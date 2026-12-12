import { createHmac } from "crypto";
import type { APIGatewayProxyEventV2 } from "aws-lambda";

jest.mock("../src/sqsPublisher", () => ({ publishPaymentEvent: jest.fn() }));

import { publishPaymentEvent } from "../src/sqsPublisher";
import { handler } from "../src/handler";

const SECRET = "test-webhook-secret";
const QUEUE_URL = "https://sqs.us-east-1.amazonaws.com/123456789012/payment-events";
const ORDER_ID = "ORD01M28P44G5FG8RJPM579EH56FV";
const PAYMENT_ID = "5c1e9e2a-6b3e-4b9b-9c3a-1a2b3c4d5e6f";

const notification = (data: Record<string, unknown> = {}, top: Record<string, unknown> = {}) => ({
  action: "order.processed",
  type: "order",
  date_created: "2026-09-11T16:52:02.736053815Z",
  live_mode: false,
  data: { id: ORDER_ID, external_reference: PAYMENT_ID, status: "processed", status_detail: "accredited", ...data },
  ...top,
});

function buildEvent(body: string, options: { dataId?: string; headers?: Record<string, string>; base64?: boolean; tsMs?: number } = {}): APIGatewayProxyEventV2 {
  const dataId = options.dataId ?? ORDER_ID;
  const ts = String(options.tsMs ?? Date.now());
  const requestId = "req-1";
  const v1 = createHmac("sha256", SECRET).update(`id:${dataId};request-id:${requestId};ts:${ts};`).digest("hex");
  return {
    body: options.base64 ? Buffer.from(body).toString("base64") : body,
    isBase64Encoded: options.base64 ?? false,
    queryStringParameters: { "data.id": dataId, type: "order" },
    headers: { "x-signature": `ts=${ts},v1=${v1}`, "x-request-id": requestId, ...options.headers },
  } as unknown as APIGatewayProxyEventV2;
}

describe("webhook handler", () => {
  const originalEnv = process.env;
  beforeEach(() => {
    jest.clearAllMocks();
    process.env = { ...originalEnv, PAYMENT_EVENTS_QUEUE_URL: QUEUE_URL, PROVIDER_WEBHOOK_SECRET: SECRET };
    delete process.env.WEBHOOK_TIMESTAMP_TOLERANCE_SECONDS;
  });
  afterAll(() => { process.env = originalEnv; });

  it("publica na SQS e responde 200 para uma notificação válida", async () => {
    const result = await handler(buildEvent(JSON.stringify(notification())));

    expect(result.statusCode).toBe(200);
    expect(publishPaymentEvent).toHaveBeenCalledTimes(1);
    expect(publishPaymentEvent).toHaveBeenCalledWith(QUEUE_URL, expect.objectContaining({
      providerEventId: `${ORDER_ID}:PAYMENT_APPROVED`, paymentId: PAYMENT_ID, eventType: "PAYMENT_APPROVED", provider: "MERCADOPAGO",
    }));
  });

  it("aceita corpo em base64 e nomes de header em maiúsculas", async () => {
    const event = buildEvent(JSON.stringify(notification()), { base64: true });
    event.headers = { "X-Signature": event.headers["x-signature"], "X-Request-Id": "req-1" };

    expect((await handler(event)).statusCode).toBe(200);
    expect(publishPaymentEvent).toHaveBeenCalledTimes(1);
  });

  it("reentrega da mesma notificação publica o mesmo providerEventId (idempotência no Spring)", async () => {
    await handler(buildEvent(JSON.stringify(notification())));
    await handler(buildEvent(JSON.stringify(notification()), { headers: { "x-retry": "1" } }));

    const [first, second] = (publishPaymentEvent as jest.Mock).mock.calls.map(([, event]) => event.providerEventId);
    expect(first).toBe(second);
  });

  it("responde 401 e não publica com assinatura inválida", async () => {
    const event = buildEvent(JSON.stringify(notification()));
    event.headers["x-signature"] = "ts=1,v1=forjada";

    expect((await handler(event)).statusCode).toBe(401);
    expect(publishPaymentEvent).not.toHaveBeenCalled();
  });

  it("responde 401 com timestamp fora da janela, mesmo com assinatura correta", async () => {
    const result = await handler(buildEvent(JSON.stringify(notification()), { tsMs: Date.now() - 600_000 }));

    expect(result.statusCode).toBe(401);
    expect(publishPaymentEvent).not.toHaveBeenCalled();
  });

  it("respeita a tolerância configurada por variável de ambiente", async () => {
    process.env.WEBHOOK_TIMESTAMP_TOLERANCE_SECONDS = "1800";

    expect((await handler(buildEvent(JSON.stringify(notification()), { tsMs: Date.now() - 600_000 }))).statusCode).toBe(200);
  });

  it.each(["x-signature", "x-request-id"])("responde 401 sem o header %s", async (header) => {
    const event = buildEvent(JSON.stringify(notification()));
    delete event.headers[header];

    expect((await handler(event)).statusCode).toBe(401);
  });

  it("responde 401 sem o parâmetro data.id na query", async () => {
    const event = buildEvent(JSON.stringify(notification()));
    event.queryStringParameters = { type: "order" };

    expect((await handler(event)).statusCode).toBe(401);
    expect(publishPaymentEvent).not.toHaveBeenCalled();
  });

  it("responde 401 quando o data.id do corpo difere do assinado", async () => {
    const result = await handler(buildEvent(JSON.stringify(notification({ id: "ORD01ADULTERADA" }))));

    expect(result.statusCode).toBe(401);
    expect(publishPaymentEvent).not.toHaveBeenCalled();
  });

  it("responde 400 e não publica quando o JSON é malformado", async () => {
    expect((await handler(buildEvent("{ json invalido"))).statusCode).toBe(400);
    expect(publishPaymentEvent).not.toHaveBeenCalled();
  });

  it.each(["external_reference", "status"])("responde 400 sem data.%s", async (field) => {
    const result = await handler(buildEvent(JSON.stringify(notification({ [field]: undefined }))));

    expect(result.statusCode).toBe(400);
    expect(publishPaymentEvent).not.toHaveBeenCalled();
  });

  it.each([
    ["status não terminal", notification({ status: "action_required", status_detail: "waiting_transfer" })],
    ["tópico diferente de order", notification({}, { type: "payment" })],
  ])("responde 200 sem publicar para %s", async (_label, body) => {
    const result = await handler(buildEvent(JSON.stringify(body)));

    expect(result.statusCode).toBe(200);
    expect(publishPaymentEvent).not.toHaveBeenCalled();
  });

  it("responde 500 quando a publicação na SQS falha — o provedor reenvia", async () => {
    (publishPaymentEvent as jest.Mock).mockRejectedValueOnce(new Error("SQS indisponível"));
    const errorSpy = jest.spyOn(console, "error").mockImplementation(() => {});

    expect((await handler(buildEvent(JSON.stringify(notification())))).statusCode).toBe(500);
    errorSpy.mockRestore();
  });

  it.each(["PAYMENT_EVENTS_QUEUE_URL", "PROVIDER_WEBHOOK_SECRET"])("responde 500 sem a variável %s", async (name) => {
    delete process.env[name];

    expect((await handler(buildEvent(JSON.stringify(notification())))).statusCode).toBe(500);
    expect(publishPaymentEvent).not.toHaveBeenCalled();
  });

  it("não loga a assinatura nem o segredo ao rejeitar", async () => {
    const warnSpy = jest.spyOn(console, "warn").mockImplementation(() => {});
    const event = buildEvent(JSON.stringify(notification()));
    event.headers["x-signature"] = "ts=1,v1=assinatura-sensivel";

    await handler(event);

    const logged = warnSpy.mock.calls.flat().join(" ");
    expect(logged).not.toContain("assinatura-sensivel");
    expect(logged).not.toContain(SECRET);
    warnSpy.mockRestore();
  });
});
