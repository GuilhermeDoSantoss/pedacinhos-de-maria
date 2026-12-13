# ADR-0001 — SQS Standard, não FIFO; sem assumir exactly-once

> **Situação (dez/2026):** em vigor. O provedor passou a ser a OpenPix (ADR-0010); onde se lê Mercado Pago, leia provedor.

## Contexto
O Mercado Pago notifica a Webhook Lambda, e o Spring (Render) pode estar dormindo ou reiniciando (cold start de 87–95 s). Entre as duas Lambdas fica uma fila que absorve essa indisponibilidade sem perder eventos de pagamento.

## Decisão
Usar **SQS Standard** (`PaymentEventsQueue`) com uma **DLQ** (`PaymentEventsDlq`), assumindo entrega *pelo menos uma vez* e sem ordem global. Configuração em `infra/template.yaml`: visibility timeout 60 s, `maxReceiveCount` 5, retenção de 4 dias na fila e de 14 dias na DLQ, criptografia gerenciada pela SQS.

## Motivo
FIFO custaria throughput e a complexidade de `MessageGroupId`/`MessageDeduplicationId` sem benefício real: o domínio (`Payment.apply()`) já tolera duplicidade (`DUPLICATE`) e fora de ordem (`IGNORED_OUT_OF_ORDER`).

## Consequências
- A idempotência vive no Spring. A Webhook gera um `providerEventId` determinístico (`{orderId}:{eventType}`), então reenvios do provedor e reentregas da SQS colapsam em `DUPLICATE`.
- A SQS nunca é a garantia de correção financeira; é só transporte e recuperação.
- Mensagens que esgotam as tentativas ficam 14 dias na DLQ, com alarme (ADR-0006).
