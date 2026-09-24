# ADR-0003 — A regra financeira nunca sai do Spring

## Contexto
A Fase 2 introduz duas Lambdas em TypeScript no caminho de processamento de pagamento. Existe o risco real de o domínio `Payment` acabar duplicado, parcial ou totalmente, em TypeScript.

## Decisão
Webhook Lambda e Consumer Lambda são **só integration boundary** — autenticam, normalizam, transportam e classificam resultado HTTP. Nenhuma delas decide o que um evento *significa* para o estado financeiro de um pagamento. Essa decisão é sempre de `Payment.apply()` (Java), acionada através de `ProcessPaymentEventUseCase`, já existente e testado na Fase 1.

## Motivo
Duas fontes de verdade financeira (uma em Java, outra em TypeScript) divergem silenciosamente ao longo do tempo — é o tipo de bug que só aparece em produção, tarde, e é caro de diagnosticar porque exige comparar o comportamento de duas implementações independentes da mesma regra.

## Consequência
Nenhuma das duas Lambdas acessa MongoDB, conhece `PaymentStatus`/`ApplyEventResult`, ou reimplementa qualquer parte da máquina de estados. Mudar uma regra de negócio (ex.: uma nova transição de estado) nunca exige tocar em código TypeScript.
