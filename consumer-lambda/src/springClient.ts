import { signRequest } from "./hmacSigner";

/**
 * Classificação do resultado da chamada — a única decisão que esta Lambda
 * toma sobre o resultado HTTP é "concluir a mensagem" vs "deixar retry via
 * SQS acontecer" (ver matriz de retry aprovada). Nunca decide nada sobre o
 * significado financeiro do evento — isso é só do Spring.
 */
export type SpringCallOutcome =
  | { kind: "SUCCESS"; result: string }
  | { kind: "PERMANENT_FAILURE"; status: number }
  | { kind: "RETRYABLE_FAILURE"; status?: number; reason: string };

/**
 * Timeout da chamada HTTP em si, abaixo do timeout total configurado para a
 * função Lambda (10s, ver ADR-0006) — deixa margem para o overhead da
 * própria invocação (parsing, assinatura) sem estourar o timeout da função
 * no meio de uma chamada de rede que talvez nem retorne.
 */
const REQUEST_TIMEOUT_MS = 8_000;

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
    const response = await fetch(`${baseUrl}/internal/payments/${paymentId}/events`, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "X-Signature": signature,
        "X-Timestamp": String(timestamp),
      },
      body: rawBody,
      signal: controller.signal,
    });

    if (response.ok) {
      const payload = (await response.json().catch(() => ({}))) as { result?: string };
      return { kind: "SUCCESS", result: payload.result ?? "UNKNOWN" };
    }

    // 400/404: erro permanente do lado do payload/evento — nenhum retry vai
    // corrigir um paymentId inexistente ou um payload inválido (ver matriz
    // de retry aprovada).
    if (response.status === 400 || response.status === 404) {
      return { kind: "PERMANENT_FAILURE", status: response.status };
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
