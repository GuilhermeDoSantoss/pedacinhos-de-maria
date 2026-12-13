# ADR-0004 — Segredos separados, nunca compartilhados

> **Situação (dez/2026):** a separação continua em vigor, com outros nomes (ADR-0010): (1) a Webhook guarda só a **chave pública** do webhook da OpenPix (`OPENPIX_WEBHOOK_PUBLIC_KEY`), que não é segredo; (2) o HMAC Consumer → Spring não mudou; (3) o Render guarda o AppID da OpenPix (`APP_OPENPIX_APP_ID`) no lugar do access token do Mercado Pago.

## Contexto
Há dois saltos autenticados: Mercado Pago → Webhook Lambda e Consumer Lambda → Spring. O Spring também guarda o access token do Mercado Pago.

## Decisão
Três segredos independentes:
1. **Chave do webhook do Mercado Pago** (painel Suas integrações): só na Webhook (`PROVIDER_WEBHOOK_SECRET`).
2. **HMAC Consumer → Spring**: na Consumer (`CONSUMER_SPRING_HMAC_SECRET`) e no Render (`app.internal.payment-events-hmac-secret`). Assinatura `HMAC-SHA256("{timestamp}.{rawBody}")`, tolerância de 60 s.
3. **Access token do Mercado Pago**: só no Render.

Os dois primeiros entram no deploy como parâmetros `NoEcho` do `infra/template.yaml` e viram variáveis de ambiente das Lambdas, criptografadas em repouso pela AWS. Nenhum vai para o Git, para `samconfig.toml` ou para logs.

## Motivo
O comprometimento de um segredo não compromete os outros saltos, e cada um se rotaciona sozinho. Variáveis de ambiente (em vez do Parameter Store previsto antes) evitam SDK, permissão IAM e código de leitura em Lambdas que hoje têm zero dependências de runtime.

## Consequências
Quem tem `lambda:GetFunctionConfiguration` na conta enxerga os segredos; aceitável numa conta de um único dono. Migrar para SSM SecureString é uma mudança local se a conta ganhar mais operadores.

## Em discussão
O HMAC interno assina timestamp e corpo, mas não o caminho (`paymentId`). Com a confirmação junto ao provedor da Fase 6 (`external_reference == paymentId`), o ganho de assinar o caminho é pequeno, então **não foi implementado**. Decidir com o dono do projeto antes de reabrir.
