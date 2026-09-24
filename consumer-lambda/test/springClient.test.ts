import { sendPaymentEvent } from "../src/springClient";

const BASE_URL = "https://pedacinho-de-maria.onrender.com";
const PAYMENT_ID = "5c1e9e2a-6b3e-4b9b-9c3a-1a2b3c4d5e6f";
const SECRET = "consumer-spring-secret";

function mockFetchOnce(response: Partial<Response> & { ok: boolean; status: number }) {
  (global.fetch as jest.Mock).mockResolvedValueOnce({
    json: async () => ({ result: "APPLIED" }),
    ...response,
  });
}

describe("sendPaymentEvent", () => {
  beforeEach(() => {
    global.fetch = jest.fn();
  });

  it("retorna SUCCESS e o result do corpo quando o Spring responde 2xx", async () => {
    mockFetchOnce({ ok: true, status: 200, json: async () => ({ result: "APPLIED" }) } as Response);

    const outcome = await sendPaymentEvent(BASE_URL, PAYMENT_ID, { eventType: "PAYMENT_APPROVED" }, SECRET);

    expect(outcome).toEqual({ kind: "SUCCESS", result: "APPLIED" });
  });

  it("chama a URL e os headers corretos", async () => {
    mockFetchOnce({ ok: true, status: 200 } as Response);

    await sendPaymentEvent(BASE_URL, PAYMENT_ID, { eventType: "PAYMENT_APPROVED" }, SECRET);

    expect(global.fetch).toHaveBeenCalledWith(
      `${BASE_URL}/internal/payments/${PAYMENT_ID}/events`,
      expect.objectContaining({
        method: "POST",
        headers: expect.objectContaining({
          "Content-Type": "application/json",
          "X-Signature": expect.any(String),
          "X-Timestamp": expect.any(String),
        }),
      })
    );
  });

  it.each([400, 404])("retorna PERMANENT_FAILURE para status %i", async (status) => {
    mockFetchOnce({ ok: false, status } as Response);

    const outcome = await sendPaymentEvent(BASE_URL, PAYMENT_ID, {}, SECRET);

    expect(outcome).toEqual({ kind: "PERMANENT_FAILURE", status });
  });

  it("retorna RETRYABLE_FAILURE com reason hmac_rejected para 401", async () => {
    mockFetchOnce({ ok: false, status: 401 } as Response);

    const outcome = await sendPaymentEvent(BASE_URL, PAYMENT_ID, {}, SECRET);

    expect(outcome).toEqual({ kind: "RETRYABLE_FAILURE", status: 401, reason: "hmac_rejected" });
  });

  it("retorna RETRYABLE_FAILURE para 409 — concorrência não é erro permanente", async () => {
    mockFetchOnce({ ok: false, status: 409 } as Response);

    const outcome = await sendPaymentEvent(BASE_URL, PAYMENT_ID, {}, SECRET);

    expect(outcome).toEqual({ kind: "RETRYABLE_FAILURE", status: 409, reason: "http_error" });
  });

  it("retorna RETRYABLE_FAILURE para 503 (warmup)", async () => {
    mockFetchOnce({ ok: false, status: 503 } as Response);

    const outcome = await sendPaymentEvent(BASE_URL, PAYMENT_ID, {}, SECRET);

    expect(outcome).toEqual({ kind: "RETRYABLE_FAILURE", status: 503, reason: "http_error" });
  });

  it("retorna RETRYABLE_FAILURE para 5xx não mapeado", async () => {
    mockFetchOnce({ ok: false, status: 502 } as Response);

    const outcome = await sendPaymentEvent(BASE_URL, PAYMENT_ID, {}, SECRET);

    expect(outcome).toEqual({ kind: "RETRYABLE_FAILURE", status: 502, reason: "http_error" });
  });

  it("retorna RETRYABLE_FAILURE quando a chamada lança (timeout/conexão recusada)", async () => {
    (global.fetch as jest.Mock).mockRejectedValueOnce(new Error("ECONNREFUSED"));

    const outcome = await sendPaymentEvent(BASE_URL, PAYMENT_ID, {}, SECRET);

    expect(outcome.kind).toBe("RETRYABLE_FAILURE");
  });
});