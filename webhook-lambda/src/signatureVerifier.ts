import { createHmac, timingSafeEqual } from "crypto";

/**
 * Verifica a assinatura `x-signature` das notificações do Mercado Pago (Orders API).
 *
 * Contrato oficial: header `ts={timestamp em ms},v1={hmac}`; manifesto
 * `id:{data.id da query};request-id:{header x-request-id};ts:{ts};`; v1 = HMAC-SHA256 hex
 * do manifesto com a chave secreta do webhook. O corpo NÃO entra na assinatura: ele é só uma dica
 * não autenticada e o backend deve confirmar o estado consultando o provedor (ADR-0002/0003).
 * É um esquema diferente do HMAC interno Consumer→Spring (ADR-0004); nunca misturar.
 */
export type SignatureResult = "VALID" | "MISSING_FIELDS" | "MALFORMED" | "STALE" | "MISMATCH";

export interface SignatureInput {
  signatureHeader: string | undefined;
  requestIdHeader: string | undefined;
  dataId: string | undefined;
  secret: string;
  toleranceSeconds: number;
  nowMs?: number;
}

export function verifyMercadoPagoSignature(input: SignatureInput): SignatureResult {
  const { signatureHeader, requestIdHeader, dataId, secret, toleranceSeconds } = input;
  if (!signatureHeader || !requestIdHeader || !dataId) return "MISSING_FIELDS";

  const { ts, v1 } = parseSignatureHeader(signatureHeader);
  if (!ts || !v1 || !/^\d{1,16}$/.test(ts)) return "MALFORMED";

  // Documentado em milissegundos; aceita segundos (10 dígitos) por segurança. O manifesto usa o ts original.
  const tsMs = ts.length <= 10 ? Number(ts) * 1000 : Number(ts);
  if (Math.abs((input.nowMs ?? Date.now()) - tsMs) > toleranceSeconds * 1000) return "STALE";

  const manifest = `id:${dataId};request-id:${requestIdHeader};ts:${ts};`;
  const expected = Buffer.from(createHmac("sha256", secret).update(manifest).digest("hex"), "utf8");
  const provided = Buffer.from(v1.toLowerCase(), "utf8");

  // timingSafeEqual lança com tamanhos diferentes: tratado como "não confere".
  return expected.length === provided.length && timingSafeEqual(expected, provided) ? "VALID" : "MISMATCH";
}

function parseSignatureHeader(header: string): { ts?: string; v1?: string } {
  const parts: Record<string, string> = {};
  for (const part of header.split(",")) {
    const index = part.indexOf("=");
    if (index > 0) parts[part.slice(0, index).trim()] = part.slice(index + 1).trim();
  }
  return { ts: parts.ts, v1: parts.v1 };
}
