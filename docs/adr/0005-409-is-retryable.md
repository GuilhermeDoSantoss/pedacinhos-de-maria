# ADR-0005 — 409 (PaymentConcurrencyException) é retryable, não permanente

## Contexto
`ProcessPaymentEventUseCase` lança `PaymentConcurrencyException` (HTTP 409) quando esgota 3 tentativas internas de atualização condicional do `Payment` por corrida com outra escrita. É tentador tratar todo 4xx como erro do cliente.

## Decisão
O 409 deste endpoint é **retryable**, como 5xx, 503 (`WarmupGateFilter`), 401 e falhas de rede. A Consumer relança, e a SQS reentrega até a DLQ.

## Motivo
O 409 não diz que o evento está errado; diz que havia concorrência no momento. Reentregar minutos depois tem boa chance de sucesso. Descartar perderia um evento financeiro legítimo.

## Consequências
A matriz da Consumer (`springClient.ts`) trata 409 como transitório. Só um 2xx cujo corpo respeite o contrato de `PaymentEventResponse` conclui a mensagem; 400/404 seguem o ADR-0007. Não "corrigir" o 409 para erro de cliente sem reler este ADR.
