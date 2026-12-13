import { signRequest } from "./hmacSigner";

/** Valores de ApplyEventResult devolvidos pelo Spring (PaymentEventResponse). */
export type PaymentEventResult = "APPLIED" | "DUPLICATE" | "IGNORED_OUT_OF_ORDER" | "ANOMALY";
const VALID_RESULTS: readonly string[] = ["APPLIED", "DUPLICATE", "IGNORED_OUT_OF_ORDER", "ANOMALY"];

/**
 * Classificação do resultado da chamada. Só um 2xx com corpo válido conclui a
 * mensagem (SUCCESS); qualquer outro desfecho deixa a SQS reentregar até a DLQ
 * (ADR-0007). REJECTED = 400/404 do Spring: reentregue como os demais, mas
 * logado à parte. Nunca decide o significado financeiro do evento — isso é do Spring.
 */
export type SpringCallOutcome =
  | { kind: "SUCCESS"; result: PaymentEventResult }
  | { kind: "REJECTED"; status: number }
  | { kind: "RETRYABLE_FAILURE"; status?: number; reason: string };

/**
 * Timeout da chamada HTTP em si, abaixo do timeout total configurado para a
 * função Lambda (10s, ver ADR-0006) — deixa margem para o overhead da
 * própria invocação (parsing, assinatura) sem estourar o timeout da função
 * no meio de uma chamada de rede que talvez nem retorne.
 */
const REQUEST_TIMEOUT_MS = 8_000;

/** 2xx só vale com o contrato de PaymentEventResponse: mesmo paymentId e um result conhecido. */
async function readAppliedResult(response: Response, paymentId: string): Promise<SpringCallOutcome> {
  const payload = (await response.json().catch(() => null)) as { paymentId?: unknown; result?: unknown } | null;
  if (payload?.paymentId === paymentId && typeof payload.result === "string" && VALID_RESULTS.includes(payload.result)) {
    return { kind: "SUCCESS", result: payload.result as PaymentEventResult };
  }
  return { kind: "RETRYABLE_FAILURE", status: response.status, reason: "invalid_response" };
}

export async function sendPaymentEvent(
  baseUrl: string,
  paymentId: string,
  body: Record<string, unknown>,
  secret: string
): Promise<SpringCallOutcome> {
  const rawBody = JSON.stringify(body);
  const timestamp = Math.floor(Date.now() / 1000);
  const signature = signRequest(rawBody, secret, timestamp);

  const controller = new AbortController();
  const timeoutHandle = setTimeout(() => controller.abort(), REQUEST_TIMEOUT_MS);

  try {
    const response = await fetch(`${baseUrl}/internal/payments/${encodeURIComponent(paymentId)}/events`, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "X-Signature": signature,
        "X-Timestamp": String(timestamp),
      },
      body: rawBody,
      // Um redirecionamento do host do Spring nunca leva corpo e assinatura para outro destino: vira falha
      // de rede (reentrega pela fila), como qualquer outra indisponibilidade.
      redirect: "error",
      signal: controller.signal,
    });

    if (response.ok) {
      return await readAppliedResult(response, paymentId);
    }

    // 400/404 não são descartados (ADR-0007): 404 pode ser corrida com a gravação do
    // Payment ou pagamento órfão; 400 indica bug de normalização. Ambos pedem reentrega
    // limitada e DLQ, não perda silenciosa de um evento financeiro.
    if (response.status === 400 || response.status === 404) {
      return { kind: "REJECTED", status: response.status };
    }

    // 401: a única causa realmente transitória possível é a latência de
    // rede atrasar a chegada do request para além da janela de 60s no
    // momento em que o Spring verifica — não "clock skew" propriamente
    // dito, já que cada tentativa gera timestamp e assinatura novos (ver
    // hmacSigner.ts), o que já elimina desalinhamento sistemático entre
    // relógios como causa recorrente. Um secret divergente entre Consumer
    // e Spring é determinístico (todo retry falha igual) e não é
    // "corrigido" por retry — mas classificar como permanente e não
    // relançar removeria a mensagem da fila sem nunca passar pela DLQ
    // (mesmo problema que existia para JSON/contrato inválido antes da
    // correção em handler.ts/eventValidator.ts). Mantido retryable: o
    // pior caso é esgotar as 5 tentativas e cair na DLQ do mesmo jeito,
    // com o alerta de segurança abaixo já disparado desde a 1ª tentativa —
    // a detecção não fica esperando a DLQ para acontecer.
    if (response.status === 401) {
      return { kind: "RETRYABLE_FAILURE", status: 401, reason: "hmac_rejected" };
    }

    // 409 (PaymentConcurrencyException) e 503 (WarmupGateFilter) e qualquer
    // 5xx não mapeado: todos transitórios — ver análise específica do 409
    // no contrato aprovado (não é "erro do cliente", é concorrência
    // temporária já esgotada do lado do Spring).
    return { kind: "RETRYABLE_FAILURE", status: response.status, reason: "http_error" };
  } catch (err) {
    // Timeout (AbortError), DNS, conexão recusada — Render possivelmente
    // ainda em cold start. Tratado igual a 5xx.
    return { kind: "RETRYABLE_FAILURE", reason: err instanceof Error ? err.name : "unknown_error" };
  } finally {
    clearTimeout(timeoutHandle);
  }
}
