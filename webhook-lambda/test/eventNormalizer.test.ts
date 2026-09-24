import { normalize, RawProviderPayload, UnsupportedPaymentStatusError, MissingRequiredFieldError } from "../src/eventNormalizer";

function basePayload(overrides: Partial<RawProviderPayload> = {}): RawProviderPayload {
  return {
    event_id: "mp-evt-8f3a2b91",
    external_reference: "5c1e9e2a-6b3e-4b9b-9c3a-1a2b3c4d5e6f",
    order_code: "PM-7X2K9",
    status: "approved",
    occurred_at: "2026-09-23T14:32:10Z",
    provider: "SANDBOX",
    ...overrides,
  };
}

describe("normalize", () => {
  it("normaliza um evento approved para PAYMENT_APPROVED", () => {
    const result = normalize(basePayload());

    expect(result).toEqual({
      schemaVersion: 1,
      providerEventId: "mp-evt-8f3a2b91",
      paymentId: "5c1e9e2a-6b3e-4b9b-9c3a-1a2b3c4d5e6f",
      orderCode: "PM-7X2K9",
      eventType: "PAYMENT_APPROVED",
      occurredAt: "2026-09-23T14:32:10Z",
      provider: "SANDBOX",
      payload: basePayload(),
    });
  });

  it.each([
    ["failed", "PAYMENT_FAILED"],
    ["expired", "PAYMENT_EXPIRED"],
    ["cancelled", "PAYMENT_CANCELLED"],
  ])("normaliza status %s para %s", (status, expectedType) => {
    const result = normalize(basePayload({ status }));
    expect(result.eventType).toBe(expectedType);
  });

  it("lança UnsupportedPaymentStatusError para status desconhecido", () => {
    expect(() => normalize(basePayload({ status: "pending_review" }))).toThrow(UnsupportedPaymentStatusError);
  });

  it("nunca normaliza para PROVIDER_ACCEPTED — esse status não existe no mapeamento", () => {
    // Documenta a decisão aprovada (Opção A do caso CREATED): mesmo que um
    // provider hipotético mande algo como status "accepted", este contrato
    // não o reconhece — precisaria ser adicionado explicitamente ao
    // STATUS_TO_EVENT_TYPE se essa decisão mudar no futuro.
    expect(() => normalize(basePayload({ status: "accepted" }))).toThrow(UnsupportedPaymentStatusError);
  });

  it("lança MissingRequiredFieldError quando event_id está ausente", () => {
    const invalid = basePayload();
    // @ts-expect-error — simula payload malformado vindo de fora
    delete invalid.event_id;

    expect(() => normalize(invalid)).toThrow(MissingRequiredFieldError);
  });

  it("lança MissingRequiredFieldError quando external_reference está ausente", () => {
    const invalid = basePayload();
    // @ts-expect-error — simula payload malformado vindo de fora
    delete invalid.external_reference;

    expect(() => normalize(invalid)).toThrow(MissingRequiredFieldError);
  });

  it("orderCode é opcional — normaliza mesmo sem ele", () => {
    const invalid = basePayload();
    delete invalid.order_code;

    const result = normalize(invalid);

    expect(result.orderCode).toBeUndefined();
  });
});