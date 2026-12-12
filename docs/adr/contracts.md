# Contratos do pipeline de pagamentos

Fluxo: Customer App → Spring Boot → OpenPix → webhook-lambda → SQS → consumer-lambda → Spring Boot → confirmação financeira → cozinha. **O webhook sozinho nunca confirma pagamento**: ele só leva o Spring a consultar a cobrança na OpenPix (`GET /api/v1/charge/{paymentId}`), e é essa consulta autenticada que decide.

## 1. OpenPix → API Gateway → Webhook Lambda
`POST /webhooks/openpix` (HTTP API, payload v2).
- Header: `x-webhook-signature`, assinatura RSA-SHA256 do **corpo bruto**, em Base64. Verificada com a chave pública do webhook do mesmo ambiente da conta (`OPENPIX_WEBHOOK_PUBLIC_KEY`, parâmetro `OpenPixWebhookPublicKey`).
- Corpo (campos usados): `event`, `charge.correlationID` (= `paymentId`), `charge.status`. Nenhum outro campo sai da Lambda.
- Respostas: 200 publicado ou sem ação; 401 assinatura ausente ou inválida; 400 corpo ilegível ou sem referência; 413 corpo acima de 256 KiB; 500 falha de SQS ou configuração.
- Mapeamento: `OPENPIX:CHARGE_COMPLETED` e `OPENPIX:CHARGE_COMPLETED_NOT_SAME_CUSTOMER_PAYER` → `PAYMENT_APPROVED`; `OPENPIX:CHARGE_EXPIRED` → `PAYMENT_EXPIRED`; demais eventos → ignorados (200). *Formato real do webhook ainda não conferido em sandbox.*

## 2. Webhook Lambda → SQS (`NormalizedPaymentEvent`, `schemaVersion: 1`)
`schemaVersion`, `providerEventId` (`{paymentId}:{eventType}`), `paymentId`, `eventType`, `occurredAt` (ISO-8601 UTC), `provider` (`OPENPIX`), `payload` = `{event, chargeStatus}`. Atributo de mensagem `eventType`, só para métricas.

## 3. SQS → Consumer Lambda
Batch size 1, `maxReceiveCount` 5, visibility 60 s, DLQ 14 dias. O Consumer valida o contrato (`eventValidator.ts`): `schemaVersion` 1, `providerEventId`, `paymentId` (`^[A-Za-z0-9_-]{1,64}$`), `provider`, `occurredAt` válida, `eventType` ∈ {APPROVED, FAILED, EXPIRED, CANCELLED}. Qualquer falha relança a mensagem (ADR-0007).

## 4. Consumer Lambda → Spring
`POST {SPRING_BASE_URL}/internal/payments/{paymentId}/events`
- Headers: `X-Timestamp` (epoch s), `X-Signature = HMAC-SHA256(segredo interno, "{timestamp}.{rawBody}")` em hex, tolerância de 60 s (`HmacSignatureVerifier`). O caminho não é assinado (ver ADR-0004).
- Corpo: o evento sem `paymentId`.
- Sucesso: 200 com `{paymentId, result}`, `result` ∈ {APPLIED, DUPLICATE, IGNORED_OUT_OF_ORDER, ANOMALY} e o mesmo `paymentId` da URL. Qualquer outro 2xx é `invalid_response` e é reentregue.
- Reentrega até a DLQ: 400, 404, 401, 409, 5xx, 503 de warm-up, timeout (8 s) e falha de rede.