# ADR-0006 — Dimensionamento de timeout/SQS a partir do cold start real do Render

## Contexto
O Render pode dormir; o cold start observado em produção está na faixa de **87–95 segundos**. A Consumer Lambda precisa tolerar isso sem prender recursos indefinidamente nem perder eventos.

## Decisão
- **Lambda timeout: 10s.** Casos normais respondem em bem menos de 1s (mesma ordem de grandeza dos logins reais pós-warmup já medidos no projeto); 10s dá margem generosa sem prender a Lambda esperando um Render genuinamente inacessível.
- **Visibility timeout: 60s** (6× o timeout da função — recomendação padrão da AWS para evitar reentrega prematura durante um retry em voo).
- **maxReceiveCount: 5**, cobrindo cerca de 4 minutos de tentativas espaçadas por 60s: a 3ª tentativa (~t=120s) já ocorre além do pior cold start observado (95s); as tentativas 4 e 5 são margem de segurança para um cold start atipicamente longo ou um segundo problema transitório concatenado (ex.: Mongo Atlas lento logo após o boot).
- **Batch size: 1** — mantém a semântica de erro isolada por mensagem; custo de invocações extra é irrelevante no volume deste projeto.
- **DelaySeconds: 0** — nenhuma razão para atrasar a primeira tentativa; o espaçamento entre tentativas já vem do visibility timeout.
- **DLQ** após as 5 tentativas — nunca descarte silencioso.

## Motivo
Não aumentar o timeout da Lambda para cobrir o cold start inteiro (~90s) prendendo recursos caros e frágeis; em vez disso, falhar rápido e deixar o SQS reagendar, confiando na matemática acima para garantir que uma tentativa dentro da janela de 5 ocorra depois do cold start terminar.

## Importante
Estes valores são o ponto de partida calculado a partir do cold start já medido — **não são definitivos até validação empírica** do comportamento real do endpoint novo em produção. Ficam como configuração de infraestrutura (não hardcoded em lógica de negócio) exatamente para permitir ajuste sem redeploy de código.
