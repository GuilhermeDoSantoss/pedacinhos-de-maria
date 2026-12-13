import type { APIGatewayProxyEventV2, APIGatewayProxyStructuredResultV2 } from "aws-lambda";
import { loadPublicKey, verifyOpenPixSignature } from "./signatureVerifier";
import { normalize, MissingRequiredFieldError } from "./eventNormalizer";
import { publishPaymentEvent } from "./sqsPublisher";

/** O exemplo oficial de cobrança paga tem cerca de 5 KB; acima deste limite não é um webhook da OpenPix. */
const MAX_BODY_BYTES = 256 * 1024;
const STRICT_BASE64 = /^(?:[A-Za-z0-9+/]{4})*(?:[A-Za-z0-9+/]{2}==|[A-Za-z0-9+/]{3}=)?$/;
const LOGGABLE_EVENT = /^[A-Z0-9_:]{1,80}$/;

/**
 * Autentica o webhook da OpenPix/Woovi (RSA-SHA256 dos bytes do corpo), normaliza para o contrato interno,
 * publica na SQS e responde. NUNCA acessa Mongo, conhece Payment/Order, decide validade de negócio ou fala
 * com WebSocket (ADR-0003). O evento publicado é só um gatilho: o Spring consulta a OpenPix antes de agir.
 *
 * Respostas (a OpenPix reenvia, até 8 tentativas, quando recebe erro HTTP ou não consegue entregar):
 * 200 = publicado na SQS (confirmado) ou autêntico sem ação; 401 = assinatura ausente ou inválida;
 * 400 = corpo ilegível ou evento acionável sem referência válida; 413 = corpo acima do limite;
 * 500 = falha nossa (SQS ou configuração): nunca 200, para o evento não se perder antes da fila.
 * Nenhum log contém corpo, assinatura, chave ou dados do comprador.
 */
export async function handler(event: APIGatewayProxyEventV2): Promise<APIGatewayProxyStructuredResultV2> {
  try {
    return await receive(event);
  } catch (err) {
    console.error(`WEBHOOK_UNEXPECTED_FAILURE errorType=${errorType(err)}`);
    return { statusCode: 500, body: "Falha ao processar webhook" };
  }
}

async function receive(event: APIGatewayProxyEventV2): Promise<APIGatewayProxyStructuredResultV2> {
  const queueUrl = process.env.PAYMENT_EVENTS_QUEUE_URL;
  const publicKey = loadPublicKey(process.env.OPENPIX_WEBHOOK_PUBLIC_KEY);

  if (!queueUrl || !publicKey) {
    console.error(`WEBHOOK_MISCONFIGURED reason=${queueUrl ? "invalid_or_missing_public_key" : "missing_queue_url"}`);
    return { statusCode: 500, body: "Configuração ausente" };
  }

  const body = readBodyBytes(event);
  if (body === "TOO_LARGE") {
    console.warn("WEBHOOK_REJECTED reason=body_too_large");
    return { statusCode: 413, body: "Payload grande demais" };
  }
  if (body === "INVALID_BASE64") {
    console.warn("WEBHOOK_REJECTED reason=invalid_base64_body");
    return { statusCode: 400, body: "Payload inválido" };
  }

  const signature = verifyOpenPixSignature({
    signatureHeader: headerValue(event.headers, "x-webhook-signature"),
    body,
    publicKey,
  });
  if (signature !== "VALID") {
    console.warn(`WEBHOOK_REJECTED reason=invalid_signature detail=${signature}`);
    return { statusCode: 401, body: "Assinatura inválida" };
  }

  // Só depois de autenticado o corpo é interpretado.
  let raw: unknown;
  try {
    raw = JSON.parse(body.toString("utf8"));
  } catch {
    console.warn("WEBHOOK_REJECTED reason=malformed_json");
    return { statusCode: 400, body: "Payload inválido" };
  }

  let normalized;
  try {
    normalized = normalize(raw, new Date(event.requestContext?.timeEpoch ?? Date.now()));
  } catch (err) {
    if (err instanceof MissingRequiredFieldError) {
      console.warn(`WEBHOOK_REJECTED reason=missing_or_invalid_field field=${err.field}`);
      return { statusCode: 400, body: err.field === "body" ? "Payload inválido" : "Payload não suportado" };
    }
    throw err;
  }
  if (!normalized) {
    console.info(`WEBHOOK_IGNORED reason=not_actionable event=${loggableEvent(raw)}`);
    return { statusCode: 200, body: "OK" };
  }

  try {
    await publishPaymentEvent(queueUrl, normalized);
  } catch (err) {
    // Falha nossa: 500 faz a OpenPix reenviar, e o reenvio é idempotente porque o providerEventId é
    // determinístico (ADR-0001/0002). Nunca responder sucesso sem a publicação confirmada.
    console.error(`WEBHOOK_PUBLISH_FAILURE providerEventId=${normalized.providerEventId} errorType=${errorType(err)}`);
    return { statusCode: 500, body: "Falha ao processar webhook" };
  }
  console.info(`WEBHOOK_ACCEPTED providerEventId=${normalized.providerEventId} eventType=${normalized.eventType} paymentId=${normalized.paymentId}`);
  return { statusCode: 200, body: "OK" };
}

/** Os bytes exatos que a OpenPix assinou: o API Gateway entrega o corpo como texto UTF-8 ou em Base64. */
function readBodyBytes(event: APIGatewayProxyEventV2): Buffer | "TOO_LARGE" | "INVALID_BASE64" {
  const body = event.body ?? "";
  if (!event.isBase64Encoded) {
    // Cada caractere ocupa ao menos 1 byte: corta o excesso evidente antes de alocar.
    if (body.length > MAX_BODY_BYTES) return "TOO_LARGE";
    const bytes = Buffer.from(body, "utf8");
    return bytes.length > MAX_BODY_BYTES ? "TOO_LARGE" : bytes;
  }
  if (body.length > Math.ceil(MAX_BODY_BYTES / 3) * 4) return "TOO_LARGE";
  return STRICT_BASE64.test(body) ? Buffer.from(body, "base64") : "INVALID_BASE64";
}

function headerValue(headers: Record<string, string | undefined> | undefined, name: string): string | undefined {
  for (const [key, value] of Object.entries(headers ?? {})) {
    if (key.toLowerCase() === name) return value;
  }
  return undefined;
}

/** Só nomes no formato dos eventos da OpenPix vão para o log; qualquer outro texto vira "unknown". */
function loggableEvent(raw: unknown): string {
  const event = typeof raw === "object" && raw !== null ? (raw as Record<string, unknown>).event : undefined;
  return typeof event === "string" && LOGGABLE_EVENT.test(event) ? event : "unknown";
}

/** Só o nome da classe do erro: a mensagem pode carregar detalhes internos. */
function errorType(err: unknown): string {
  const name = err instanceof Error ? err.name : typeof err;
  return /^[A-Za-z0-9_]{1,64}$/.test(name) ? name : "unknown";
}
