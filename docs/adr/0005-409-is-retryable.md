# ADR-0005 — 409 (PaymentConcurrencyException) é retryable, não permanente

## Contexto
`ProcessPaymentEventUseCase` lança `PaymentConcurrencyException` (HTTP 409) quando esgota 3 tentativas internas de atualização condicional do `Payment` por corrida com outra escrita concorrente. A tentação natural é tratar todo 4xx como "erro do cliente, não retentar".

## Decisão
409 vindo deste endpoint é tratado como **retryable** pela Consumer Lambda — mesma categoria de 503/5xx —, não como erro permanente.

## Motivo
Um 409 aqui não significa que o evento está errado; significa que havia concorrência real no exato momento em que o Spring tentou processar, e ele já tentou 3 vezes sozinho sem sucesso. Uma nova tentativa, vinda da Consumer Lambda alguns segundos/minutos depois (via retentrega natural do SQS), tem boa chance de suceder porque a corrida original já se resolveu. Tratar isso como permanente descartaria silenciosamente um evento financeiro legítimo só por ter batido numa janela de concorrência — um bug sério de perda de dado financeiro.

## Consequência
A matriz de retry da Consumer Lambda trata 409 explicitamente como transitório (ver `springClient.ts`). Um futuro desenvolvedor lendo o código não deve "corrigir" isso para tratar 409 como erro de cliente sem reler este ADR primeiro.
