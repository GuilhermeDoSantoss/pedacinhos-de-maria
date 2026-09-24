# ADR-0004 — Dois secrets HMAC separados, nunca compartilhados

## Contexto
A Fase 2 tem dois saltos que precisam de autenticidade: Provider → Webhook Lambda, e Consumer Lambda → Spring.

## Decisão
Cada salto usa um secret HMAC **próprio e independente**:
- Provider → Webhook Lambda: secret de verificação do provider (algoritmo exato definido na Fase 3, quando o provider real for escolhido), armazenado no AWS Systems Manager Parameter Store, lido só pela Webhook Lambda.
- Consumer Lambda → Spring: secret dedicado, no Parameter Store (para a Lambda) e em variável de ambiente no Render (para o Spring — `app.internal.payment-events-hmac-secret`, sem default).

## Motivo
Comprometer um segredo nunca deve comprometer o outro salto. Também mantém as responsabilidades de rotação separadas — trocar o secret do provider (ex.: exigido por ele periodicamente) nunca exige coordenar uma mudança no Spring, e vice-versa.

## Consequência
Nenhuma das três partes (provider, Webhook Lambda, Consumer Lambda, Spring) precisa conhecer um segredo que não seja estritamente o seu. O Spring nunca recebe nem valida a assinatura do provider — só a do salto Consumer→Spring.
