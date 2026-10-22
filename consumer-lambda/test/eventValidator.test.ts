import { validateNormalizedPaymentEvent, InvalidEventContractError } from "../src/eventValidator";

function validEvent(overrides: Record<string, unknown> = {}): Record<string, unknown> {
  return {
    schemaVersion: 1,
    providerEventId: "mp-evt-1",
    paymentId: "payment-id-1",
    orderCode: "PM-7X2K9",
    eventType: "PAYMENT_APPROVED",
    occurredAt: "2026-09-23T14:32:10Z",
    provider: "SANDBOX",
    payload: { raw: true },
    ...overrides,
  };
}

describe("validateNormalizedPaymentEvent", () => {
  it("aceita um evento válido e completo", () => {
    const result = validateNormalizedPaymentEvent(validEvent());
    expect(result.paymentId).toBe("payment-id-1");
  });

  it("aceita um evento válido sem os campos opcionais orderCode/payload", () => {
    const event = validEvent();
    delete event.orderCode;
    delete event.payload;

    const result = validateNormalizedPaymentEvent(event);
    expect(result.orderCode).toBeUndefined();
  });

  it("rejeita corpo que não é objeto", () => {
    expect(() => validateNormalizedPaymentEvent("uma string qualquer")).toThrow(InvalidEventContractError);
    expect(() => validateNormalizedPaymentEvent(null)).toThrow(InvalidEventContractError);
    expect(() => validateNormalizedPaymentEvent(42)).toThrow(InvalidEventContractError);
  });

  it("rejeita schemaVersion ausente", () => {
    const event = validEvent();
    delete event.schemaVersion;
    expect(() => validateNormalizedPaymentEvent(event)).toThrow(InvalidEventContractError);
  });

  it("rejeita schemaVersion diferente de 1", () => {
    expect(() => validateNormalizedPaymentEvent(validEvent({ schemaVersion: 999 }))).toThrow(
      InvalidEventContractError
    );
  });

  it("rejeita providerEventId ausente", () => {
    const event = validEvent();
    delete event.providerEventId;
    expect(() => validateNormalizedPaymentEvent(event)).toThrow(InvalidEventContractError);
  });

  it("rejeita providerEventId vazio", () => {
    expect(() => validateNormalizedPaymentEvent(validEvent({ providerEventId: "" }))).toThrow(
      InvalidEventContractError
    );
  });

  it("rejeita providerEventId só com espaços", () => {
    expect(() => validateNormalizedPaymentEvent(validEvent({ providerEventId: "   " }))).toThrow(
      InvalidEventContractError
    );
  });

  it("rejeita paymentId ausente", () => {
    const event = validEvent();
    delete event.paymentId;
    expect(() => validateNormalizedPaymentEvent(event)).toThrow(InvalidEventContractError);
  });

  it("rejeita paymentId vazio", () => {
    expect(() => validateNormalizedPaymentEvent(validEvent({ paymentId: "" }))).toThrow(InvalidEventContractError);
  });

  it.each(["../../actuator/env", "a/b", "a?b=1", "a#b", "a b", "a.b", "a%2Fb", "x".repeat(65)])(
    "rejeita paymentId com formato inseguro para URL: %s",
    (paymentId) => {
      expect(() => validateNormalizedPaymentEvent(validEvent({ paymentId }))).toThrow(InvalidEventContractError);
    }
  );

  it("aceita paymentId no formato UUID gerado pelo CreatePaymentUseCase", () => {
    expect(() =>
      validateNormalizedPaymentEvent(validEvent({ paymentId: "5c1e9e2a-6b3e-4b9b-9c3a-1a2b3c4d5e6f" }))
    ).not.toThrow();
  });

  it("não reproduz o paymentId inválido na mensagem de erro", () => {
    expect(() => validateNormalizedPaymentEvent(validEvent({ paymentId: "../segredo?x=1" }))).toThrow(
      expect.objectContaining({ message: expect.not.stringContaining("segredo") })
    );
  });

  it("rejeita eventType ausente", () => {
    const event = validEvent();
    delete event.eventType;
    expect(() => validateNormalizedPaymentEvent(event)).toThrow(InvalidEventContractError);
  });

  it("rejeita eventType fora do conjunto permitido", () => {
    expect(() => validateNormalizedPaymentEvent(validEvent({ eventType: "PROVIDER_ACCEPTED" }))).toThrow(
      InvalidEventContractError
    );
    expect(() => validateNormalizedPaymentEvent(validEvent({ eventType: "ALGO_INVENTADO" }))).toThrow(
      InvalidEventContractError
    );
  });

  it.each(["PAYMENT_APPROVED", "PAYMENT_FAILED", "PAYMENT_EXPIRED", "PAYMENT_CANCELLED"])(
    "aceita eventType válido: %s",
    (eventType) => {
      expect(() => validateNormalizedPaymentEvent(validEvent({ eventType }))).not.toThrow();
    }
  );

  it("rejeita occurredAt ausente", () => {
    const event = validEvent();
    delete event.occurredAt;
    expect(() => validateNormalizedPaymentEvent(event)).toThrow(InvalidEventContractError);
  });

  it("rejeita occurredAt em formato inválido", () => {
    expect(() => validateNormalizedPaymentEvent(validEvent({ occurredAt: "não é uma data" }))).toThrow(
      InvalidEventContractError
    );
  });

  it("rejeita provider ausente", () => {
    const event = validEvent();
    delete event.provider;
    expect(() => validateNormalizedPaymentEvent(event)).toThrow(InvalidEventContractError);
  });

  it("rejeita provider vazio", () => {
    expect(() => validateNormalizedPaymentEvent(validEvent({ provider: "" }))).toThrow(InvalidEventContractError);
  });

  it("rejeita orderCode presente com tipo diferente de string", () => {
    expect(() => validateNormalizedPaymentEvent(validEvent({ orderCode: 123 }))).toThrow(InvalidEventContractError);
  });

  it("rejeita payload presente que não é objeto", () => {
    expect(() => validateNormalizedPaymentEvent(validEvent({ payload: "não é objeto" }))).toThrow(
      InvalidEventContractError
    );
    expect(() => validateNormalizedPaymentEvent(validEvent({ payload: ["array", "não é permitido"] }))).toThrow(
      InvalidEventContractError
    );
  });

  it("rejeita o payload mínimo do exemplo do problema relatado ({ schemaVersion: 1 })", () => {
    expect(() => validateNormalizedPaymentEvent({ schemaVersion: 1 })).toThrow(InvalidEventContractError);
  });
});
