import { createHmac } from "crypto";
import type { APIGatewayProxyEventV2 } from "aws-lambda";

jest.mock("../src/sqsPublisher", () => ({
  publishPaymentEvent: jest.fn(),
}));

import { publishPaymentEvent } from "../src/sqsPublisher";
import { handler } from "../src/handler";

const SECRET = "test-provider-secret";
const QUEUE_URL = "https://sqs.us-east-1.amazonaws.com/123456789012/payment-events";

function sign(body: string, timestamp: number): string {
  return createHmac("sha256", SECRET).update(`${timestamp}.${body}`).digest("hex");
}

function buildEvent(body: string, headersOverride: Record<string, string> = {}): APIGatewayProxyEventV2 {
  const timestamp = Math.floor(Date.now() / 1000);
  const headers: Record<string, string> = {
    "x-timestamp": String(timestamp),
    "x-signature": sign(body, timestamp),
    ...headersOverride,
  };

  return {
    body,
    headers,
  } as unknown as APIGatewayProxyEventV2;
}

describe("webhook handler", () => {
  const originalEnv = process.env;

  beforeEach(() => {
    jest.clearAllMocks();
    process.env = {
      ...originalEnv,
      PAYMENT_EVENTS_QUEUE_URL: QUEUE_URL,
      PROVIDER_WEBHOOK_SECRET: SECRET,
    };
  });

  afterAll(() => {
    process.env = originalEnv;
  });

  it("publica na SQS e responde 200 para um evento válido", async () => {
    const body = JSON.stringify({
      event_id: "mp-evt-1",
      external_reference: "payment-id-1",
      order_code: "PM-7X2K9",
      status: "approved",
      occurred_at: "2026-09-23T14:32:10Z",
      provider: "SANDBOX",
    });

    const result = await handler(buildEvent(body));

    expect(result.statusCode).toBe(200);
    expect(publishPaymentEvent).toHaveBeenCalledTimes(1);
    expect(publishPaymentEvent).toHaveBeenCalledWith(
      QUEUE_URL,
      expect.objectContaining({ providerEventId: "mp-evt-1", eventType: "PAYMENT_APPROVED" })
    );
  });

  it("responde 401 e não publica quando a assinatura é inválida", async () => {
    const body = JSON.stringify({ event_id: "mp-evt-1" });
    const event = buildEvent(body, { "x-signature": "assinatura-forjada" });

    const result = await handler(event);

    expect(result.statusCode).toBe(401);
    expect(publishPaymentEvent).not.toHaveBeenCalled();
  });

  it("responde 400 e não publica quando o JSON é malformado", async () => {
    const body = "{ json invalido";
    const timestamp = Math.floor(Date.now() / 1000);
    const event = {
      body,
      headers: { "x-timestamp": String(timestamp), "x-signature": sign(body, timestamp) },
    } as unknown as APIGatewayProxyEventV2;

    const result = await handler(event);

    expect(result.statusCode).toBe(400);
    expect(publishPaymentEvent).not.toHaveBeenCalled();
  });

  it("responde 400 quando o status do provider não é suportado", async () => {
    const body = JSON.stringify({
      event_id: "mp-evt-1",
      external_reference: "payment-id-1",
      status: "pending_review",
      occurred_at: "2026-09-23T14:32:10Z",
      provider: "SANDBOX",
    });

    const result = await handler(buildEvent(body));

    expect(result.statusCode).toBe(400);
    expect(publishPaymentEvent).not.toHaveBeenCalled();
  });

  it("responde 500 quando a publicação na SQS falha", async () => {
    (publishPaymentEvent as jest.Mock).mockRejectedValueOnce(new Error("SQS indisponível"));

    const body = JSON.stringify({
      event_id: "mp-evt-1",
      external_reference: "payment-id-1",
      status: "approved",
      occurred_at: "2026-09-23T14:32:10Z",
      provider: "SANDBOX",
    });

    const result = await handler(buildEvent(body));

    expect(result.statusCode).toBe(500);
  });

  it("responde 500 quando variáveis de ambiente obrigatórias estão ausentes", async () => {
    delete process.env.PAYMENT_EVENTS_QUEUE_URL;
    const body = JSON.stringify({ event_id: "mp-evt-1" });

    const result = await handler(buildEvent(body));

    expect(result.statusCode).toBe(500);
    expect(publishPaymentEvent).not.toHaveBeenCalled();
  });
});