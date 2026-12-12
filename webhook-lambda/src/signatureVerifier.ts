import { createPublicKey, KeyObject, verify } from "crypto";

/**
 * Verifica a assinatura `x-webhook-signature` dos webhooks da OpenPix/Woovi.
 *
 * Contrato oficial: assinatura RSA com SHA-256 (sha256WithRSAEncryption) dos bytes do corpo recebido, em
 * Base64, conferida com a chave pública do ambiente (sandbox e produção têm chaves diferentes). O corpo é
 * verificado exatamente como chegou: nunca é interpretado nem reserializado antes.
 *
 * A assinatura NÃO cobre data nem número de sequência: um webhook autêntico capturado pode ser reapresentado
 * e continua válido. Não há proteção contra replay aqui; a proteção é o evento ser só um gatilho (o Spring
 * consulta o provedor antes de mudar qualquer estado) e ser idempotente (providerEventId determinístico).
 *
 * É um esquema diferente do HMAC interno Consumer→Spring (ADR-0004); nunca misturar.
 */
export type SignatureResult = "VALID" | "MISSING" | "MALFORMED" | "MISMATCH";

export interface SignatureInput {
  signatureHeader: string | undefined;
  body: Buffer;
  publicKey: KeyObject;
}

/** RSA de 4096 bits gera 684 caracteres em Base64; acima disso não é uma assinatura. */
const MAX_SIGNATURE_LENGTH = 1024;
const STRICT_BASE64 = /^(?:[A-Za-z0-9+/]{4})*(?:[A-Za-z0-9+/]{2}==|[A-Za-z0-9+/]{3}=)?$/;
const PEM_HEADER = "-----BEGIN PUBLIC KEY-----";

/**
 * Lê a chave pública CONFIGURADA (variável de ambiente): o PEM em Base64, como a OpenPix publica, ou o PEM
 * direto. Devolve undefined para qualquer coisa que não seja uma chave pública RSA. A chave nunca vem da
 * requisição.
 */
export function loadPublicKey(configured: string | undefined): KeyObject | undefined {
  const value = configured?.trim();
  if (!value) return undefined;

  const pem = value.startsWith(PEM_HEADER) ? value : decodeBase64Pem(value);
  if (!pem) return undefined;

  try {
    const key = createPublicKey({ key: pem, format: "pem" });
    return key.type === "public" && key.asymmetricKeyType === "rsa" ? key : undefined;
  } catch {
    return undefined;
  }
}

export function verifyOpenPixSignature(input: SignatureInput): SignatureResult {
  const signature = input.signatureHeader;
  if (!signature || signature.trim() === "") return "MISSING";
  if (signature.length > MAX_SIGNATURE_LENGTH || !STRICT_BASE64.test(signature)) return "MALFORMED";

  try {
    return verify("sha256", input.body, input.publicKey, Buffer.from(signature, "base64")) ? "VALID" : "MISMATCH";
  } catch {
    return "MISMATCH";
  }
}

function decodeBase64Pem(value: string): string | undefined {
  if (!STRICT_BASE64.test(value)) return undefined;
  const decoded = Buffer.from(value, "base64").toString("ascii").trim();
  // Só uma chave PÚBLICA: um PEM de chave privada colado por engano é recusado.
  return decoded.startsWith(PEM_HEADER) ? decoded : undefined;
}
