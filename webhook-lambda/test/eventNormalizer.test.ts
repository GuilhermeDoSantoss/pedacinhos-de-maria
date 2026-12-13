import { MissingRequiredFieldError, normalize } from "../src/eventNormalizer";

const PAYMENT_ID = "5c1e9e2a-6b3e-4b9b-9c3a-1a2b3c4d5e6f";
const RECEIVED_AT = new Date("2026-12-12T15:00:00.000Z");

// Forma do exemplo oficial (cobrança paga), só com dados fictícios.
const payload = (event: string, charge: Record<string, unknown> = {}, top: Record<string, unknown> = {}) => ({
  event,
  charge: {
    customer: { name: "Cliente Fictício", correlationID: "11111111-2222-3333-4444-555555555555" },
    value: 3090,
    transactionID: "79a955477ca34fffae213363d5c34070",
    status: "COMPLETED",
    correlationID: PAYMENT_ID,
    expiresDate: "2026-12-12T14:35:00.000Z",
    createdAt: "2026-12-12T14:30:00.000Z",
    updatedAt: "2026-12-12T14:31:20.000Z",
    paidAt: "2026-12-12T14:31:14.824Z",
    brCode: "00020101021226950014br.gov.bcb.pix-FICTICIO",
    ...charge,
  },
  pix: { value: 3090, time: "2026-12-12T14:31:15.000Z", transactionID: "79a955477ca34fffae213363d5c34070" },
  ...top,
});

describe("normalize (OpenPix)", () => {
  it("cobrança paga vira gatilho PAYMENT_APPROVED ligado ao correlationID da cobrança", () => {
    expect(normalize(payload("OPENPIX:CHARGE_COMPLETED"), RECEIVED_AT)).toEqual({
      schemaVersion: 1,
      providerEventId: `${PAYMENT_ID}:PAYMENT_APPROVED`,
      paymentId: PAYMENT_ID,
      eventType: "PAYMENT_APPROVED",
      occurredAt: "2026-12-12T14:31:14.824Z",
      provider: "OPENPIX",
      payload: { event: "OPENPIX:CHARGE_COMPLETED", chargeStatus: "COMPLETED" },
    });
  });

  it("cobrança expirada vira gatilho PAYMENT_EXPIRED com a data do vencimento", () => {
    const event = normalize(payload("OPENPIX:CHARGE_EXPIRED", { status: "EXPIRED", paidAt: undefined }, { pix: undefined }), RECEIVED_AT);
    expect(event).toMatchObject({
      providerEventId: `${PAYMENT_ID}:PAYMENT_EXPIRED`,
      paymentId: PAYMENT_ID,
      eventType: "PAYMENT_EXPIRED",
      occurredAt: "2026-12-12T14:35:00.000Z",
      payload: { event: "OPENPIX:CHARGE_EXPIRED", chargeStatus: "EXPIRED" },
    });
  });

  it("cobrança paga por pagador diferente do customer também é só um gatilho de verificação", () => {
    const event = normalize(payload("OPENPIX:CHARGE_COMPLETED_NOT_SAME_CUSTOMER_PAYER"), RECEIVED_AT);
    expect(event).toMatchObject({ providerEventId: `${PAYMENT_ID}:PAYMENT_APPROVED`, eventType: "PAYMENT_APPROVED" });
  });

  it.each([
    "OPENPIX:CHARGE_CREATED",
    "OPENPIX:TRANSACTION_RECEIVED",
    "OPENPIX:TRANSACTION_REFUND_RECEIVED",
    "OPENPIX:MOVEMENT_CONFIRMED",
    "OPENPIX:DISPUTE_CREATED",
    "OPENPIX:ALGO_NOVO",
    "openpix:charge_completed",
    "constructor",
    "toString",
  ])("evento %s não é acionável", (event) => {
    expect(normalize(payload(event), RECEIVED_AT)).toBeNull();
  });

  it.each([
    ["sem campo event (ex.: teste de cadastro do webhook)", { evento: "teste_webhook" }],
    ["event que não é texto", { event: 42, charge: { correlationID: PAYMENT_ID } }],
    ["objeto vazio", {}],
  ])("%s não é acionável", (_name, raw) => {
    expect(normalize(raw, RECEIVED_AT)).toBeNull();
  });

  it.each([
    ["nulo", null],
    ["lista", []],
    ["texto", "OPENPIX:CHARGE_COMPLETED"],
    ["número", 1],
  ])("corpo %s é rejeitado", (_name, raw) => {
    expect(() => normalize(raw, RECEIVED_AT)).toThrow(MissingRequiredFieldError);
  });

  it.each([
    ["ausente", undefined],
    ["vazio", ""],
    ["número", 123],
    ["com barra", "abc/def"],
    ["com ponto e barra", "../admin"],
    ["com espaço", "abc def"],
    ["com quebra de linha", "abc\ndef"],
    ["longo demais", "a".repeat(65)],
  ])("evento acionável com charge.correlationID %s é rejeitado", (_name, correlationID) => {
    expect(() => normalize(payload("OPENPIX:CHARGE_COMPLETED", { correlationID }), RECEIVED_AT)).toThrow(MissingRequiredFieldError);
  });

  it("nunca usa o correlationID do customer, do payer nem o transactionID do pix como referência", () => {
    const raw = {
      event: "OPENPIX:CHARGE_COMPLETED",
      charge: {
        customer: { correlationID: PAYMENT_ID },
        payer: { correlationID: PAYMENT_ID },
        transactionID: PAYMENT_ID,
      },
      pix: { transactionID: PAYMENT_ID, charge: { correlationID: PAYMENT_ID } },
      correlationID: PAYMENT_ID,
    };
    expect(() => normalize(raw, RECEIVED_AT)).toThrow(MissingRequiredFieldError);
  });

  it("evento acionável sem charge é rejeitado", () => {
    expect(() => normalize({ event: "OPENPIX:CHARGE_COMPLETED" }, RECEIVED_AT)).toThrow(MissingRequiredFieldError);
    expect(() => normalize({ event: "OPENPIX:CHARGE_EXPIRED", charge: "x" }, RECEIVED_AT)).toThrow(MissingRequiredFieldError);
  });

  it("reenvios do mesmo evento têm o mesmo providerEventId; cobranças diferentes nunca compartilham", () => {
    const first = normalize(payload("OPENPIX:CHARGE_COMPLETED"), RECEIVED_AT);
    const retry = normalize(payload("OPENPIX:CHARGE_COMPLETED", { updatedAt: "2026-12-12T14:50:00.000Z" }), new Date("2026-12-12T15:20:00.000Z"));
    const other = normalize(payload("OPENPIX:CHARGE_COMPLETED", { correlationID: "0f0f0f0f-aaaa-bbbb-cccc-121212121212" }), RECEIVED_AT);
    const expired = normalize(payload("OPENPIX:CHARGE_EXPIRED"), RECEIVED_AT);

    expect(retry?.providerEventId).toBe(first?.providerEventId);
    expect(other?.providerEventId).not.toBe(first?.providerEventId);
    expect(expired?.providerEventId).not.toBe(first?.providerEventId);
  });

  it("evento atrasado continua acionável e preserva a data original", () => {
    const event = normalize(payload("OPENPIX:CHARGE_COMPLETED", { paidAt: "2026-12-01T10:00:00.000Z" }), RECEIVED_AT);
    expect(event?.occurredAt).toBe("2026-12-01T10:00:00.000Z");
  });

  it("sem data utilizável no corpo, usa a data do pix, a de atualização e por fim a do recebimento", () => {
    expect(normalize(payload("OPENPIX:CHARGE_COMPLETED", { paidAt: undefined }), RECEIVED_AT)?.occurredAt).toBe("2026-12-12T14:31:15.000Z");
    expect(normalize(payload("OPENPIX:CHARGE_COMPLETED", { paidAt: "ontem" }, { pix: {} }), RECEIVED_AT)?.occurredAt).toBe("2026-12-12T14:31:20.000Z");
    expect(normalize(payload("OPENPIX:CHARGE_EXPIRED", { expiresDate: 5, updatedAt: null }), RECEIVED_AT)?.occurredAt).toBe(RECEIVED_AT.toISOString());
  });

  it("não repassa dados do comprador, código PIX nem valores para a fila", () => {
    const serialized = JSON.stringify(normalize(payload("OPENPIX:CHARGE_COMPLETED"), RECEIVED_AT));
    for (const forbidden of ["Cliente Fictício", "br.gov.bcb.pix", "3090", "79a955477ca34fffae213363d5c34070", "11111111-2222"]) {
      expect(serialized).not.toContain(forbidden);
    }
  });

  it("um status estranho no corpo não entra na fila", () => {
    const event = normalize(payload("OPENPIX:CHARGE_COMPLETED", { status: "x\ny".repeat(40) }), RECEIVED_AT);
    expect(event?.payload).toEqual({ event: "OPENPIX:CHARGE_COMPLETED" });
  });
});
