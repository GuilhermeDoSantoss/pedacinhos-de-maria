import { createHmac } from "crypto";
import { verifyMercadoPagoSignature } from "../src/signatureVerifier";

const SECRET = "test-webhook-secret";
const DATA_ID = "ORD01JQ4S4KY8HWQ6NA5PXB65B3D3";
const REQUEST_ID = "2066ca19-c6f1-498a-be75-1923005edd06";
const TS = "1742505638683";

function v1(manifest: string, secret = SECRET): string {
  return createHmac("sha256", secret).update(manifest).digest("hex");
}

function input(overrides: Record<string, unknown> = {}) {
  const manifest = `id:${DATA_ID};request-id:${REQUEST_ID};ts:${TS};`;
  return {
    signatureHeader: `ts=${TS},v1=${v1(manifest)}`,
    requestIdHeader: REQUEST_ID,
    dataId: DATA_ID,
    secret: SECRET,
    toleranceSeconds: 300,
    nowMs: Number(TS),
    ...overrides,
  } as Parameters<typeof verifyMercadoPagoSignature>[0];
}

describe("verifyMercadoPagoSignature", () => {
  it("aceita o manifesto exatamente como no exemplo oficial (id em maiúsculas, ts em ms)", () => {
    expect(verifyMercadoPagoSignature(input())).toBe("VALID");
  });

  it("aceita espaços ao redor das partes do header e v1 em maiúsculas", () => {
    const sig = v1(`id:${DATA_ID};request-id:${REQUEST_ID};ts:${TS};`).toUpperCase();
    expect(verifyMercadoPagoSignature(input({ signatureHeader: `ts=${TS} , v1=${sig}` }))).toBe("VALID");
  });

  it("aceita ts em segundos, mantendo o ts original no manifesto", () => {
    const ts = "1742505638";
    const sig = v1(`id:${DATA_ID};request-id:${REQUEST_ID};ts:${ts};`);
    expect(verifyMercadoPagoSignature(input({ signatureHeader: `ts=${ts},v1=${sig}`, nowMs: 1742505638000 }))).toBe("VALID");
  });

  it.each(["signatureHeader", "requestIdHeader", "dataId"])("rejeita com %s ausente", (field) => {
    expect(verifyMercadoPagoSignature(input({ [field]: undefined }))).toBe("MISSING_FIELDS");
  });

  it.each(["ts=abc,v1=ff", `ts=${TS}`, "v1=ff", "lixo", `ts=${TS},v1=`])("rejeita header malformado: %p", (header) => {
    expect(verifyMercadoPagoSignature(input({ signatureHeader: header }))).toBe("MALFORMED");
  });

  it("trata header vazio como campo ausente", () => {
    expect(verifyMercadoPagoSignature(input({ signatureHeader: "" }))).toBe("MISSING_FIELDS");
  });

  it("rejeita timestamp fora da tolerância, nos dois sentidos", () => {
    expect(verifyMercadoPagoSignature(input({ nowMs: Number(TS) + 301_000 }))).toBe("STALE");
    expect(verifyMercadoPagoSignature(input({ nowMs: Number(TS) - 301_000 }))).toBe("STALE");
    expect(verifyMercadoPagoSignature(input({ nowMs: Number(TS) + 299_000 }))).toBe("VALID");
  });

  it("respeita a tolerância configurada", () => {
    expect(verifyMercadoPagoSignature(input({ nowMs: Number(TS) + 600_000, toleranceSeconds: 900 }))).toBe("VALID");
  });

  it("rejeita quando data.id, request-id ou secret não são os assinados", () => {
    expect(verifyMercadoPagoSignature(input({ dataId: "ORD01OUTRA" }))).toBe("MISMATCH");
    expect(verifyMercadoPagoSignature(input({ dataId: DATA_ID.toLowerCase() }))).toBe("MISMATCH");
    expect(verifyMercadoPagoSignature(input({ requestIdHeader: "outro-request-id" }))).toBe("MISMATCH");
    expect(verifyMercadoPagoSignature(input({ secret: "secret-errado" }))).toBe("MISMATCH");
  });

  it("rejeita assinatura com tamanho diferente sem lançar exceção", () => {
    expect(verifyMercadoPagoSignature(input({ signatureHeader: `ts=${TS},v1=abc` }))).toBe("MISMATCH");
  });

  it("rejeita ts adulterado no header (o ts faz parte do manifesto)", () => {
    const sig = v1(`id:${DATA_ID};request-id:${REQUEST_ID};ts:${TS};`);
    expect(verifyMercadoPagoSignature(input({ signatureHeader: `ts=${Number(TS) + 1},v1=${sig}`, nowMs: Number(TS) }))).toBe("MISMATCH");
  });
});
