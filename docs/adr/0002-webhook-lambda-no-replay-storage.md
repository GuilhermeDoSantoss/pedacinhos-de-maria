# ADR-0002 — Webhook Lambda sem armazenamento próprio de replay

## Contexto
Um webhook pode ser reenviado pelo provider ou capturado e reenviado por um atacante. É preciso decidir onde a proteção contra replay vive.

## Opções consideradas
- **A.** Webhook Lambda com armazenamento próprio (ex.: DynamoDB) de `eventId`s já vistos.
- **B.** Webhook Lambda sem estado próprio — valida só assinatura + timestamp; a deduplicação definitiva fica no domínio Spring, via `providerEventId` + `Payment.hasProcessedEvent()` (já implementado na Fase 1).

## Decisão
Opção B.

## Motivo
O domínio já resolve corretamente o problema que a Opção A tentaria resolver de novo, em outra tecnologia, com outro estado a manter — um replay que passe da assinatura/timestamp ainda chega ao Spring e vira `DUPLICATE`, sem efeito financeiro nem de estado. Adicionar DynamoDB só para isso seria uma segunda fonte de verdade sobre "o que já foi processado", exatamente o tipo de duplicação de responsabilidade que o projeto evita deliberadamente (ver ADR-0003).

## Consequência
A Webhook Lambda fica mais fina, mais barata e mais simples de testar. Um replay bem-sucedido do ponto de vista de transporte ainda é inofensivo — o custo é, no máximo, uma mensagem SQS extra processada e descartada como `DUPLICATE`.
