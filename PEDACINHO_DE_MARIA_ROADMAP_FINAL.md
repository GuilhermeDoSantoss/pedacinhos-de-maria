# Pedacinho de Maria — Roadmap final

Situação em 13/12/2026, branch `integration/c2-clean`. Abertura prevista do restaurante: 15/12/2026.

> **Atualização de 16/12/2026.** As PRs #1 a #9 foram mescladas na `master` (`b7d9a1d`, CI verde com 2.410 testes).
> A produção opera com pedidos de balcão e o PIX online desligado. O estado atual da versão está em
> [`docs/operations/RELEASE-NOTES-1.2.0-rc.1.md`](docs/operations/RELEASE-NOTES-1.2.0-rc.1.md) e o parecer de go-live em
> [`docs/operations/PARECER-HOMOLOGACAO-GO-LIVE.md`](docs/operations/PARECER-HOMOLOGACAO-GO-LIVE.md). As seções abaixo ficam como registro de 13/12.

Este documento substitui o roadmap de 12/12/2026. Ele separa o que está pronto no código do que só pode ser
concluído fora dele (provedores, nuvem e publicação). Nenhum item das seções C e D foi executado: dependem de
credenciais e de autorização da proprietária.

Legenda de evidência:

- **Local**: `mvn clean verify`, suítes Node e Jest executadas na máquina de desenvolvimento.
- **CI**: GitHub Actions, com MongoDB descartável e subida real do Spring Boot em perfil `prod`.
- **Stub**: navegador real (Chrome headless) contra backend simulado.

## A. Implementado e validado

| Item | Evidência |
|---|---|
| Cardápio, acompanhamentos, extras, bebidas e pedido sem cadastro, e-mail ou CPF | Local, CI, Stub |
| Pedido no balcão (segue direto para a cozinha) e pedido online (nasce aguardando pagamento) | Local, CI |
| PIX Copia e Cola na própria página, sem redirecionamento, com prazo, retomada após recarga e consulta periódica | Local, Stub |
| Domínio financeiro: reserva atômica da cobrança, valor conferido, expiração, cancelamento, reconciliação por consulta autenticada ao provedor | Local, CI (Mongo) |
| Gateway OpenPix em Java: criação idempotente (`return_existing`), `correlationID` igual ao `paymentId`, BRL em centavos exatos, BR Code validado, timeouts de 5 s e 10 s, respostas ambíguas tratadas como desconhecidas | Local (servidor simulado) |
| Seleção de provedor fechada por padrão: sem `PAYMENT_PROVIDER` o pagamento online fica indisponível; simulação proibida em `prod` e no Render | Local, CI |
| Remoção do Checkout Pro; adapter Mercado Pago só consulta e cancela cobranças antigas | Local, CI |
| Webhook Lambda no contrato da OpenPix (assinatura RSA-SHA256 do corpo bruto, chave pública configurada, normalização, SQS) | Local (Jest 84), handlers empacotados |
| Consumer Lambda (validação do evento, HMAC interno, sem seguir redirecionamentos) | Local (Jest 81) |
| Rota interna `/internal/payments/**` autenticada por HMAC; evento é só gatilho, o Spring consulta o provedor antes de mudar estado | Local, CI |
| WhatsApp C1, C2 e C3: consentimento, opt-out pelo cliente e pela cozinha, envio idempotente do aviso de pedido pronto, webhook da Meta com HMAC, retenção com proteção contra reenvio (desligada por padrão), logs sem dados pessoais | Local, CI (Mongo) |
| Kitchen Dashboard: fila em tempo real, mudança de estado condicional, aviso de desconexão e recuperação, timeouts, formulários seguros, opt-out | Local, Stub |
| Admin: aprovação e recusa de funcionários, formulários seguros, timeouts | Local, Stub |
| Landing e identidade visual dos quatro frontends | Local, Stub |
| Proteções HTTP: limite de corpo, limite de tentativas de login (global e por e-mail), limite por pedido nas rotas de pagamento, Swagger desligado em produção | Local, CI |
| CI: suíte completa, testes MongoDB, quatro frontends, duas Lambdas e smoke HTTP em perfil `prod` | CI (execuções 49068308204 e 49068312569 no commit `37d5bc0`) |

## B. Corrigido nesta rodada

Cinco commits sobre `37d5bc0`, publicados em `integration/c2-clean` (head `344216a`); CI verde nas execuções
49097230472 e 49097236468, com os 61 testes MongoDB e o smoke HTTP.

| Commit | Problema confirmado | Correção |
|---|---|---|
| `45437df` | Os limites de requisição comparavam o caminho bruto. `/api/v1/auth/logi%6E` chegava ao login sem passar por nenhum limite. | Os filtros passam a usar o caminho decodificado, o mesmo que o Spring usa para rotear. |
| `45437df` | Um 404 em uma variação de maiúsculas do código do pedido apagava o contador do pedido verdadeiro. | O 404 devolve só a própria requisição ao contador, sem zerar a janela. |
| `5953d93` | `POST /orders` aceitava pedido online com o PIX indisponível: o pedido ficava preso aguardando um pagamento impossível. | O backend recusa com 409 antes de gravar. O pedido no balcão não muda. |
| `4c2a709` | Criar pedido não era idempotente: novo toque ou nova tentativa após timeout criava pedidos em dobro. | Cabeçalho opcional `Idempotency-Key`, gravado no pedido com índice único e esparso no MongoDB. A mesma tentativa devolve o mesmo pedido; a mesma chave com outro conteúdo recebe 409; chave fora do formato recebe 400. |
| `8ee601c` | O Customer App não enviava chave de tentativa e o envio do pedido não tinha tempo limite. | Chave por tentativa, repetida enquanto o pedido não muda, e limite de 30 s. |
| `8ee601c` | O cliente com PIX pendente ficava preso na tela do PIX por até 3 horas, sem poder fazer outro pedido. | Botão "Fazer outro pedido" com confirmação. Sair não cancela nem cria cobrança: só esquece o pedido no aparelho. |
| `30adb07` | O `sam build` dependia de um `esbuild` instalado globalmente, fora do repositório. | `esbuild` 0.28.2 declarado nas duas Lambdas. Build conferido sem o binário global. |

Itens revisados e mantidos sem alteração, por não haver defeito comprovado: gateway OpenPix, Webhook Lambda,
Consumer Lambda, template SAM (Node.js 22, ARM64, SQS com DLQ, alarmes, retenção de logs), WhatsApp, Kitchen,
Admin e WebSocket.

Resultados locais depois das correções:

| Suíte | Resultado |
|---|---|
| Backend Java (`mvn -o -B clean verify`) | 1.531 testes, 0 falhas |
| Customer App | 164 |
| Kitchen Dashboard | 225 |
| Admin | 51 |
| Landing | 24 |
| Webhook Lambda (testes, lint, build) | 84 |
| Consumer Lambda (testes, lint, build) | 81 |
| `sam build` sem `esbuild` global | concluído |
| Smoke dos handlers empacotados | 5 de 5 |
| Smoke do Customer App em Chrome headless (backend simulado) | 19 de 19 |
| Spring Boot em perfil `prod`, banco inalcançável | contexto e Tomcat sobem; falha apenas na conexão com o banco |

Os 61 testes MongoDB (57 anteriores e 4 novos de `OrderIdempotencyMongoIntegrationTest`) e o smoke HTTP passaram no CI.

A auditoria de segurança da Fase 1 (PR #2, sobre `integration/c2-clean`) está em
`docs/security/auditoria-fase1-2026-12-13.md`.

## C. Depende de homologação externa

### OpenPix / Woovi (sandbox)

1. Criar a conta sandbox e obter o AppID e a chave pública do webhook do mesmo ambiente.
2. Criar uma cobrança real de sandbox e conferir: BR Code pagável, `expiresDate` em ISO-8601, valor em centavos.
3. Pagar no sandbox e conferir a chegada do webhook, a assinatura RSA e a liberação do pedido para a cozinha.
4. Conferir o comportamento do `DELETE` de cobrança ativa seguido de consulta. Se a consulta devolver 404, o
   código hoje trata o estado como desconhecido e mantém a cobrança como pagável (comportamento conservador).
5. Conferir o evento de teste que a OpenPix envia ao cadastrar o webhook: precisa receber 200. Se ele vier sem
   assinatura, a Lambda responde 401 e o cadastro pode ser recusado.
6. Conferir pagamento depois da expiração, reenvio do mesmo evento e eventos fora de ordem.
7. Confirmar tarifas e a exigência de dados do comprador na conta de produção.

### AWS

1. `sam deploy` em uma conta de homologação, com `OpenPixWebhookPublicKey`, `ConsumerSpringHmacSecret`,
   `SpringBaseUrl` e `AlertEmail`.
2. Confirmar a assinatura do e-mail de alarmes (SNS).
3. Cadastrar na OpenPix a URL de saída `WebhookUrl`.
4. Forçar uma falha do backend e conferir as novas tentativas e a chegada à DLQ após 5 recebimentos.

### Meta (WhatsApp Cloud API)

1. Número, conta comercial e modelo de mensagem "pedido pronto" aprovados.
2. Token de acesso, `phone number id`, `app secret` e `verify token` configurados no Render.
3. Webhook `/webhooks/whatsapp` verificado pela Meta.
4. Um envio real para um número da equipe, com conferência dos status e do opt-out por "PARAR".

## D. Depende de publicação

1. **Trocar a senha do usuário do MongoDB Atlas.** Quatro commits antigos da `master` remota contêm a URI com
   usuário e senha. A senha continua no histórico mesmo depois de removida do arquivo.
2. Merge da PR #2 em `integration/c2-clean` (atualiza a PR #1) e aguardar os três jobs do CI na PR #1.
3. Fazer o merge da PR #1 na `master` no modo "Create a merge commit".
4. Render, backend: `SPRING_PROFILES_ACTIVE=prod`, `MONGODB_URI`, `JWT_SECRET`, `PAYMENT_EVENTS_HMAC_SECRET`
   (o mesmo valor do parâmetro `ConsumerSpringHmacSecret`) e `CORS_ALLOWED_ORIGINS` com as origens do Customer
   App, da Kitchen e do Admin.
5. Render, pagamento: manter `PAYMENT_PROVIDER` vazio até o fim da homologação. Depois: `PAYMENT_PROVIDER=openpix`,
   `APP_OPENPIX_BASE_URL`, `APP_OPENPIX_APP_ID` e `APP_PAYMENT_ONLINE_CREATION_ENABLED=true`.
6. Render, frontends: quatro Static Sites apontando para a `master`, nos endereços que o código reconhece
   (`pedacinho-customer`, `pedacinho-dashboard`, `pedacinho-admin`, `pedacinhos-de-maria`).
7. Conferir depois do deploy: `/actuator/health`, cardápio, `/api/v1/payments/availability` e login da cozinha.
8. Rollback: reverter o merge na `master` ou reimplantar o deploy anterior pelo painel do Render.

## Riscos operacionais aceitos

| Risco | Situação |
|---|---|
| Não existe ação para revogar um funcionário já aprovado. O token vale 1 hora e não consulta o banco. | Para remover alguém hoje é preciso alterar o usuário no banco; em emergência, trocar o `JWT_SECRET` encerra todas as sessões. Não bloqueia a abertura. |
| Exceções inesperadas no webhook da Meta passam pelo tratador global (E2c-3). | Sem dado pessoal na rota; mantido no backlog. |
| Sem heartbeat STOMP: uma conexão interrompida em silêncio demora a ser percebida. | A cozinha recarrega os pedidos ao reconectar; mantido no backlog. |
| Limites de requisição ficam em memória, por instância. | Suficiente para uma instância no Render. |
| Pedidos criados sem `Idempotency-Key` (clientes antigos em cache) continuam sem proteção contra duplicidade. | O Customer App atual sempre envia a chave. |
