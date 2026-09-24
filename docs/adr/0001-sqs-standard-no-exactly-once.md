# ADR-0001 — SQS Standard, não FIFO; sem assumir exactly-once

## Contexto
A Fase 2 precisa de uma fila entre a Webhook Lambda e a Consumer Lambda, absorvendo indisponibilidade temporária do Spring/Render sem perder eventos de pagamento.

## Decisão
Usar **SQS Standard**, não FIFO, e desenhar todo o pipeline assumindo entrega *pelo menos uma vez*, nunca exactly-once.

## Motivo
FIFO garantiria ordem e exactly-once dentro de um `MessageGroupId`, mas custaria throughput mais baixo e a complexidade de `MessageGroupId`/`MessageDeduplicationId` — sem benefício real aqui, porque o domínio (`Payment.apply()`, já implementado na Fase 1) **já tolera** fora de ordem (`IGNORED_OUT_OF_ORDER`) e duplicidade (`DUPLICATE`) por design. Pagar o custo de FIFO para resolver um problema que o domínio já resolve seria overengineering.

## Consequência
Toda mensagem duplicada ou fora de ordem que chegar ao Spring é tratada corretamente pelo domínio, não pela infraestrutura de mensageria. Isso mantém a garantia de correção financeira em um único lugar (Java), nunca dependente do comportamento de entrega do SQS.
