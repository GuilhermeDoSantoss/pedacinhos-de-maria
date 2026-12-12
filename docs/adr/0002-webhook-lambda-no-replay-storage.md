# ADR-0002 — Webhook Lambda sem armazenamento próprio de replay

> **Situação (dez/2026):** a decisão (sem armazenamento de replay; webhook é só dica) continua em vigor. A assinatura descrita abaixo é a do Mercado Pago e foi **substituída** pela da OpenPix (ADR-0010 e `contracts.md`): RSA-SHA256 sobre o corpo bruto, sem `ts`, portanto sem janela de tempo.

## Contexto
O Mercado Pago pode reenviar notificações, e um atacante pode capturar e reenviar uma. A assinatura oficial (`x-signature: ts={ms},v1={hmac}`) cobre apenas o manifesto `id:{data.id da query};request-id:{x-request-id};ts:{ts};`. **O corpo não é assinado.**

## Decisão
- A Webhook valida a assinatura (HMAC-SHA256, comparação em tempo constante) e a janela do `ts` (padrão 300 s, ajustável por `WEBHOOK_TIMESTAMP_TOLERANCE_SECONDS`). Sem DynamoDB nem estado próprio.
- O `data.id` do corpo precisa ser igual ao `data.id` assinado da query; senão, 401.
- Respostas ao provedor (que espera 200/201 em até 22 s e reenvia a cada 15 min): **200** quando publicou na SQS ou quando a notificação é legítima mas sem ação (outro tópico, status não terminal como `action_required`); **401** assinatura inválida ou adulteração; **400** corpo ilegível ou sem campos obrigatórios; **500** falha nossa (SQS ou configuração).
- Status do corpo e `external_reference` são **dicas**. O Spring deve confirmar o estado consultando `GET /v1/orders/{id}` antes de marcar PAID (ver ADR-0003).

## Motivo
Um replay que passe da assinatura ainda chega ao Spring e vira `DUPLICATE`, sem efeito. Uma segunda fonte de verdade para "o que já foi visto" não se justifica.

## Riscos abertos
- Se o provedor reenviar mantendo o `ts` original, um reenvio após 15 min cairia fora da janela de 300 s e seria rejeitado. Os logs registram `retry` (header `x-retry`) e o motivo da rejeição para confirmar isso na AWS real; a tolerância é configurável sem novo deploy de código.
- A capitalização do `data.id` no manifesto segue o exemplo oficial da Orders API (como recebido). Confirmar com o botão "Simular" do painel.
- **Não cadastrar a URL do webhook em produção antes de a Fase 6 confirmar o estado junto ao provedor.**
