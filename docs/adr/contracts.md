# Contratos do pipeline de pagamentos

## 1. Mercado Pago → API Gateway → Webhook Lambda
`POST /webhooks/mercadopago?data.id={orderId}&type=order` (HTTP API, payload v2).
- Headers: `x-signature: ts={ms},v1={hex}`, `x-request-id`. `x-retry` é só informativo.
- Assinatura: `v1 = HMAC-SHA256(chave do webhook, "id:{data.id da query};request-id:{x-request-id};ts:{ts};")`, em hex. O `ts` precisa estar dentro de 300 s (`WEBHOOK_TIMESTAMP_TOLERANCE_SECONDS`). O corpo **não** é assinado.
- Corpo (campos usados): `type="order"`, `action`, `date_created`, `live_mode`, `data.id` (igual ao da query), `data.external_reference` (= `paymentId`), `data.status`, `data.status_detail`, `data.transactions.payments[0].id`.
- Respostas: 200 publicado ou sem ação; 401 assinatura inválida ou `data.id` adulterado; 400 JSON ilegível ou campo obrigatório ausente; 500 falha de SQS ou configuração.
- Mapeamento: `processed`+`accredited` → `PAYMENT_APPROVED`; `expired` ou detalhe `expired` → `PAYMENT_EXPIRED`; `canceled` → `PAYMENT_CANCELLED`; `failed` → `PAYMENT_FAILED`; demais estados → ignorados (200). *Mapeamento de `canceled`/`failed` sem `expired` ainda não confirmado em compra de teste.*

## 2. Webhook Lambda → SQS (`NormalizedPaymentEvent`, `schemaVersion: 1`)
`schemaVersion`, `providerEventId` (`{orderId}:{eventType}`), `paymentId`, `eventType`, `occurredAt` (ISO-8601 UTC), `provider` (`MERCADOPAGO`), `payload` = `{orderId, action, orderStatus, orderStatusDetail, providerPaymentId, liveMode}`. Atributo de mensagem `eventType`, só para métricas.

## 3. SQS → Consumer Lambda
Batch size 1, `maxReceiveCount` 5, visibility 60 s, DLQ 14 dias. O Consumer valida o contrato (`eventValidator.ts`): `schemaVersion` 1, `providerEventId`, `paymentId` (`^[A-Za-z0-9_-]{1,64}$`), `provider`, `occurredAt` válida, `eventType` ∈ {APPROVED, FAILED, EXPIRED, CANCELLED}. Qualquer falha relança a mensagem (ADR-0007).

## 4. Consumer Lambda → Spring
`POST {SPRING_BASE_URL}/internal/payments/{paymentId}/events`
- Headers: `X-Timestamp` (epoch s), `X-Signature = HMAC-SHA256(segredo interno, "{timestamp}.{rawBody}")` em hex, tolerância de 60 s (`HmacSignatureVerifier`). O caminho não é assinado (ver ADR-0004).
- Corpo: o evento sem `paymentId`.
- Sucesso: 200 com `{paymentId, result}`, `result` ∈ {APPLIED, DUPLICATE, IGNORED_OUT_OF_ORDER, ANOMALY} e o mesmo `paymentId` da URL. Qualquer outro 2xx é `invalid_response` e é reentregue.
- Reentrega até a DLQ: 400, 404, 401, 409, 5xx, 503 de warm-up, timeout (8 s) e falha de rede.