import type { SQSEvent } from "aws-lambda";

jest.mock("../src/springClient", () => ({
  sendPaymentEvent: jest.fn(),
}));

import { sendPaymentEvent } from "../src/springClient";
import { handler } from "../src/handler";

const SPRING_BASE_URL = "https://pedacinho-de-maria.onrender.com";
const HMAC_SECRET = "consumer-spring-secret";

function buildSqsEvent(body: Record<string, unknown>): SQSEvent {
  return {
    Records: [
      {
        messageId: "msg-1",
        body: JSON.stringify(body),
      } as unknown as SQSEvent["Records"][number],
    ],
  };
}

const baseEventBody = {
  schemaVersion: 1,
  providerEventId: "mp-evt-1",
  paymentId: "payment-id-1",
  orderCode: "PM-7X2K9",
  eventType: "PAYMENT_APPROVED",
  occurredAt: "2026-09-23T14:32:10Z",
  provider: "SANDBOX",
};

describe("consumer handler", () => {
  const originalEnv = process.env;

  beforeEach(() => {
    jest.clearAllMocks();
    process.env = {
      ...originalEnv,
      SPRING_BASE_URL,
      CONSUMER_SPRING_HMAC_SECRET: HMAC_SECRET,
    };
  });

  afterAll(() => {
    process.env = originalEnv;
  });

  it("não lança quando o Spring responde com sucesso", async () => {
    (sendPaymentEvent as jest.Mock).mockResolvedValueOnce({ kind: "SUCCESS", result: "APPLIED" });

    await expect(handler(buildSqsEvent(baseEventBody), {} as never, {} as never)).resolves.not.toThrow();

    expect(sendPaymentEvent).toHaveBeenCalledWith(
      SPRING_BASE_URL,
      "payment-id-1",
      expect.objectContaining({ providerEventId: "mp-evt-1" }),
      HMAC_SECRET
    );
  });

  it("não lança quando a falha é permanente (400/404) — mensagem é dada como concluída", async () => {
    (sendPaymentEvent as jest.Mock).mockResolvedValueOnce({ kind: "PERMANENT_FAILURE", status: 404 });

    await expect(handler(buildSqsEvent(baseEventBody), {} as never, {} as never)).resolves.not.toThrow();
  });

  it("lança quando a falha é transitória — permite retry via SQS", async () => {
    (sendPaymentEvent as jest.Mock).mockResolvedValueOnce({
      kind: "RETRYABLE_FAILURE",
      status: 503,
      reason: "http_error",
    });

    await expect(handler(buildSqsEvent(baseEventBody), {} as never, {} as never)).rejects.toThrow();
  });

  it("lança quando a falha é 409 (concorrência) — não tratado como permanente", async () => {
    (sendPaymentEvent as jest.Mock).mockResolvedValueOnce({
      kind: "RETRYABLE_FAILURE",
      status: 409,
      reason: "http_error",
    });

    await expect(handler(buildSqsEvent(baseEventBody), {} as never, {} as never)).rejects.toThrow();
  });

  it("lança também para falha de HMAC (401), após logar alerta de segurança", async () => {
    (sendPaymentEvent as jest.Mock).mockResolvedValueOnce({
      kind: "RETRYABLE_FAILURE",
      status: 401,
      reason: "hmac_rejected",
    });
    const errorSpy = jest.spyOn(console, "error").mockImplementation(() => {});

    await expect(handler(buildSqsEvent(baseEventBody), {} as never, {} as never)).rejects.toThrow();

    expect(errorSpy).toHaveBeenCalledWith(expect.stringContaining("CONSUMER_SECURITY_ALERT"));
    errorSpy.mockRestore();
  });

  it("não chama sendPaymentEvent quando variáveis de ambiente obrigatórias estão ausentes", async () => {
    delete process.env.SPRING_BASE_URL;

    await expect(handler(buildSqsEvent(baseEventBody), {} as never, {} as never)).rejects.toThrow(
      "CONSUMER_MISCONFIGURED"
    );
    expect(sendPaymentEvent).not.toHaveBeenCalled();
  });

  it("lança e não chama sendPaymentEvent quando o corpo da mensagem é JSON sintaticamente inválido — segue para DLQ após esgotar tentativas", async () => {
    const malformedEvent: SQSEvent = {
      Records: [
        {
          messageId: "msg-malformed",
          body: "{ isto nao e json valido",
        } as unknown as SQSEvent["Records"][number],
      ],
    };
    const errorSpy = jest.spyOn(console, "error").mockImplementation(() => {});

    await expect(handler(malformedEvent, {} as never, {} as never)).rejects.toThrow();

    expect(sendPaymentEvent).not.toHaveBeenCalled();
    expect(errorSpy).toHaveBeenCalledWith(expect.stringContaining("CONSUMER_EVENT_MALFORMED_JSON"));
    errorSpy.mockRestore();
  });

  it("lança e não chama sendPaymentEvent quando o JSON é válido mas o contrato é inválido (ex.: sem paymentId) — segue para DLQ", async () => {
    const invalidContractEvent = buildSqsEvent({ schemaVersion: 1 });
    const errorSpy = jest.spyOn(console, "error").mockImplementation(() => {});

    await expect(handler(invalidContractEvent, {} as never, {} as never)).rejects.toThrow();

    expect(sendPaymentEvent).not.toHaveBeenCalled();
    expect(errorSpy).toHaveBeenCalledWith(expect.stringContaining("CONSUMER_EVENT_INVALID_CONTRACT"));
    errorSpy.mockRestore();
  });

  it("lança e não chama sendPaymentEvent quando paymentId está vazio", async () => {
    const invalidEvent = buildSqsEvent({ ...baseEventBody, paymentId: "" });

    await expect(handler(invalidEvent, {} as never, {} as never)).rejects.toThrow();
    expect(sendPaymentEvent).not.toHaveBeenCalled();
  });

  it("lança e não chama sendPaymentEvent quando eventType é inválido", async () => {
    const invalidEvent = buildSqsEvent({ ...baseEventBody, eventType: "ALGO_INVENTADO" });

    await expect(handler(invalidEvent, {} as never, {} as never)).rejects.toThrow();
    expect(sendPaymentEvent).not.toHaveBeenCalled();
  });

  it("lança e não chama sendPaymentEvent quando schemaVersion é diferente de 1", async () => {
    const invalidEvent = buildSqsEvent({ ...baseEventBody, schemaVersion: 999 });

    await expect(handler(invalidEvent, {} as never, {} as never)).rejects.toThrow();
    expect(sendPaymentEvent).not.toHaveBeenCalled();
  });

  it("lança e não chama sendPaymentEvent quando occurredAt não é uma data válida", async () => {
    const invalidEvent = buildSqsEvent({ ...baseEventBody, occurredAt: "não é uma data" });

    await expect(handler(invalidEvent, {} as never, {} as never)).rejects.toThrow();
    expect(sendPaymentEvent).not.toHaveBeenCalled();
  });

  it("não inclui paymentId no corpo enviado ao Spring — só na URL", async () => {
    (sendPaymentEvent as jest.Mock).mockResolvedValueOnce({ kind: "SUCCESS", result: "APPLIED" });

    await handler(buildSqsEvent(baseEventBody), {} as never, {} as never);

    const [, , bodyArg] = (sendPaymentEvent as jest.Mock).mock.calls[0];
    expect(bodyArg).not.toHaveProperty("paymentId");
  });
});
