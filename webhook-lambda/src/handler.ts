import type { APIGatewayProxyEventV2, APIGatewayProxyStructuredResultV2 } from "aws-lambda";
import { verifyMercadoPagoSignature } from "./signatureVerifier";
import { normalize, MercadoPagoOrderNotification, MissingRequiredFieldError, OrderIdMismatchError } from "./eventNormalizer";
import { publishPaymentEvent } from "./sqsPublisher";

const DEFAULT_TOLERANCE_SECONDS = 300;

/**
 * Autentica o webhook do Mercado Pago, normaliza para o contrato interno, publica na SQS e responde
 * rápido (o provedor espera 200/201 em até 22 s e reenvia a cada 15 min). NUNCA acessa Mongo, conhece
 * Payment/Order, decide validade de negócio ou fala com WebSocket (ADR-0003).
 *
 * Respostas: 200 = publicado na SQS ou legítimo sem ação; 401 = assinatura inválida ou data.id adulterado;
 * 400 = corpo ilegível/incompleto (reenvio não ajuda, fica visível no painel do provedor); 500 = falha nossa
 * (SQS/configuração), o provedor reenvia depois.
 */
export async function handler(event: APIGatewayProxyEventV2): Promise<APIGatewayProxyStructuredResultV2> {
  const queueUrl = process.env.PAYMENT_EVENTS_QUEUE_URL;
  const secret = process.env.PROVIDER_WEBHOOK_SECRET;

  if (!queueUrl || !secret) {
    console.error("WEBHOOK_MISCONFIGURED missing_env_var");
    return { statusCode: 500, body: "Configuração ausente" };
  }

  const headers = normalizeHeaderKeys(event.headers ?? {});
  const dataId = event.queryStringParameters?.["data.id"];
  const retry = headers["x-retry"] ?? "0";

  const signature = verifyMercadoPagoSignature({
    signatureHeader: headers["x-signature"],
    requestIdHeader: headers["x-request-id"],
    dataId,
    secret,
    toleranceSeconds: readToleranceSeconds(),
  });
  if (signature !== "VALID") {
    console.warn(`WEBHOOK_REJECTED reason=invalid_signature detail=${signature} retry=${retry}`);
    return { statusCode: 401, body: "Assinatura inválida" };
  }

  let raw: MercadoPagoOrderNotification;
  try {
    raw = JSON.parse(readBody(event));
  } catch {
    console.warn(`WEBHOOK_REJECTED reason=malformed_json retry=${retry}`);
    return { statusCode: 400, body: "Payload inválido" };
  }

  try {
    const normalized = normalize(raw, dataId as string);
    if (!normalized) {
      console.info(`WEBHOOK_IGNORED reason=not_actionable type=${raw.type} status=${raw.data?.status} detail=${raw.data?.status_detail}`);
      return { statusCode: 200, body: "OK" };
    }
    await publishPaymentEvent(queueUrl, normalized);
    console.info(
      `WEBHOOK_ACCEPTED providerEventId=${normalized.providerEventId} eventType=${normalized.eventType} paymentId=${normalized.paymentId} retry=${retry}`
    );
    return { statusCode: 200, body: "OK" };
  } catch (err) {
    if (err instanceof OrderIdMismatchError) {
      console.warn("WEBHOOK_REJECTED reason=order_id_mismatch");
      return { statusCode: 401, body: "Assinatura inválida" };
    }
    if (err instanceof MissingRequiredFieldError) {
      console.warn(`WEBHOOK_REJECTED reason=${err.message}`);
      return { statusCode: 400, body: "Payload não suportado" };
    }
    // Falha ao publicar na SQS é nossa: 500 faz o provedor reenviar, e o reenvio é idempotente
    // porque o providerEventId é determinístico (ADR-0001/0002).
    console.error("WEBHOOK_PUBLISH_FAILURE", err);
    return { statusCode: 500, body: "Falha ao processar webhook" };
  }
}

function readBody(event: APIGatewayProxyEventV2): string {
  const body = event.body ?? "";
  return event.isBase64Encoded ? Buffer.from(body, "base64").toString("utf8") : body;
}

function readToleranceSeconds(): number {
  const configured = Number(process.env.WEBHOOK_TIMESTAMP_TOLERANCE_SECONDS);
  return Number.isFinite(configured) && configured > 0 ? configured : DEFAULT_TOLERANCE_SECONDS;
}

function normalizeHeaderKeys(headers: Record<string, string | undefined>): Record<string, string | undefined> {
  const normalized: Record<string, string | undefined> = {};
  for (const [key, value] of Object.entries(headers)) {
    normalized[key.toLowerCase()] = value;
  }
  return normalized;
}
