# ADR-0006 — Dimensionamento de timeout/SQS a partir do cold start do Render

## Contexto
O Render pode dormir; o cold start medido em produção é de **87–95 s**. A Consumer precisa tolerar isso sem prender recursos nem perder eventos.

## Decisão (todos em `infra/template.yaml`)
- **Lambda:** timeout 10 s, 128 MB, arm64, Node.js 22; `fetch` com timeout de 8 s.
- **SQS:** visibility timeout 60 s (6× o timeout da função), `maxReceiveCount` 5, batch size 1, sem delay. Cobre cerca de 4 min de tentativas: a 3ª tentativa (~120 s) já cai depois do pior cold start observado (95 s).
- **Consumer:** concorrência máxima 2 no event source, para não sobrecarregar o Spring em rajada.
- **API do webhook:** limite de 5 req/s com burst de 10.
- **DLQ:** retenção de 14 dias; alarme quando há ≥ 1 mensagem (e-mail via SNS). Alarme extra para respostas 5xx da API do webhook.
- **Logs:** retenção de 14 dias.

## Motivo
Não esticar o timeout da Lambda até cobrir o cold start (~90 s, caro e frágil). Falhar rápido e deixar a SQS reagendar.

## Consequências
- 400/404 do Spring (ADR-0007) também consomem as 5 tentativas.
- Mensagem na DLQ nunca é reprocessada sem diagnóstico: ler a mensagem e os logs, corrigir a causa e só então usar o redrive da SQS (console: "Start DLQ redrive").
- Estes valores são ponto de partida calculado, **não definitivos até a validação empírica** na AWS real. Ajustar é mudança de template, sem alterar código.
