# ADR-0003 — A regra financeira nunca sai do Spring

> **Situação (dez/2026):** em vigor. O provedor passou a ser a OpenPix (ADR-0010); onde se lê Mercado Pago, leia provedor.

## Contexto
Webhook Lambda e Consumer Lambda ficam no caminho do pagamento, escritas em TypeScript. Há o risco de o domínio `Payment` ser duplicado fora do Java.

## Decisão
As duas Lambdas são só **fronteira de integração**: autenticam, traduzem, transportam e classificam o resultado HTTP. Quem decide o que um evento significa é `Payment.apply()`, via `ProcessPaymentEventUseCase`.
- A Webhook só traduz o status do provedor para um dos 4 tipos de evento terminais e ignora o resto. Isso é tradução de formato, não regra de negócio.
- Nenhuma Lambda acessa MongoDB, conhece `PaymentStatus`/`Order` ou chama a API do Mercado Pago.
- **Fase 6:** como o corpo do webhook não é assinado, o Spring deve consultar `GET /v1/orders/{id}` e conferir `external_reference == paymentId`, valor, moeda e status antes de aplicar PAID.

## Motivo
Duas fontes de verdade financeira divergem em silêncio. Manter a regra num único lugar torna cada mudança de domínio uma mudança só em Java.

## Consequências
Mudar uma transição de estado nunca exige tocar em TypeScript. Ajustar o mapeamento de status do provedor exige tocar só na Webhook (`eventNormalizer.ts`).
