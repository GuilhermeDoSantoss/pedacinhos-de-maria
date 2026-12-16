# Finalização do projeto: roteiro de execução manual

Situação em 13/12/2026. Este documento substitui o roteiro de `homologacao-e-go-live.md`, que fica como histórico.

> **Atualização de 16/12/2026.** As PRs #1 a #9 estão mescladas e a `master` (`b7d9a1d`) está verde. Nenhuma das
> etapas abaixo foi executada ainda. A situação de cada um dos 18 cenários de homologação e o parecer de go-live
> (NO-GO para o PIX online, balcão mantido) estão em [`PARECER-HOMOLOGACAO-GO-LIVE.md`](PARECER-HOMOLOGACAO-GO-LIVE.md).

Tudo o que podia ser feito sem as contas reais já está no código, nas PRs #1, #2 e #3, com testes e CI. O que resta
depende de acesso às contas da proprietária (Atlas, OpenPix, AWS, Render, Meta) e de aprovação explícita. **Nenhum
passo abaixo foi executado.**

Ferramentas usadas nas etapas:

| Ferramenta | Uso |
|---|---|
| `scripts/homologacao/verificar-mongo.mjs` | Confere uma URI nova do Atlas antes de colocá-la no Render (somente leitura). |
| `scripts/homologacao/verificar.mjs --ambiente hml\|prod` | Verificação do ambiente real. Somente leitura por padrão; escritas só com flags. |
| `e2e/` | Suíte E2E local (provedores simulados). Roda no CI em toda PR. |
| `PaymentOperationsRunner` (perfil `p4-ops`) | Resolve pagamentos em quarentena (`inspect`, `adopt`, `close`, `acknowledge`). |

Segredos: **nunca** em chat, issue, PR, commit ou log. Ficam no gerenciador de senhas da proprietária, no Atlas, no
Render e nos parâmetros do SAM.

---

## Etapa 1 — Rotacionar e configurar o MongoDB Atlas (primeira etapa)

**Pré-requisitos:**
- acesso de administração ao projeto do Atlas;
- `cd e2e && npm ci` numa máquina autorizada;
- **o deploy ativo em produção contém o commit `1cbfbc0`** (correção do `collMod`). Sem ela, um usuário só
  `readWrite` derruba o segundo deploy. Conferir com `git merge-base --is-ancestor 1cbfbc0 <commit do deploy ativo>`;
  ver `PRE-MERGE-PRS-1-2-3.md`, seção 6.

**Configuração:**
1. Database Access → criar o usuário de **produção** `readWrite@<banco de produção>` e o de **homologação**
   `readWrite@pedacinho_hml`. Senhas geradas pelo Atlas.
2. Network Access: registrar a lista atual. Se houver `0.0.0.0/0`, ele continua por enquanto (o Render gratuito não
   tem IP fixo), mas fica anotado como risco.
3. Activity Feed: verificar acessos com o usuário antigo desde 25/07/2026.
4. Seguir `docs/security/mongodb-atlas-credential-rotation.md`, seções 4 e 6, para a troca no Render.

**Variáveis:** `MONGODB_URI` (Render, produção e homologação). Opcionais, só se precisar ajustar:
`APP_MONGO_SERVER_SELECTION_TIMEOUT` (padrão PT10S), `APP_MONGO_CONNECT_TIMEOUT` (PT10S), `APP_MONGO_READ_TIMEOUT`
(PT30S), `APP_MONGO_MAX_POOL_SIZE` (20) e `APP_MONGO_MAX_CONNECTION_IDLE_TIME` (PT5M).

**Validação:**
```bash
MONGODB_URI_VERIFICAR='<uri nova>' node scripts/homologacao/verificar-mongo.mjs
```
Depois da troca no Render: `node scripts/homologacao/verificar.mjs --ambiente prod` (o health inclui o MongoDB).

**Critério de aceite:** o script do Mongo sai com 0 (privilégio mínimo, sem papel amplo); health `UP` em produção;
pedido de balcão e cozinha funcionando por 30 minutos; **depois da sua aprovação**, usuário antigo apagado e URI
antiga recusando autenticação.

**Riscos:** com o código anterior à PR #3, um usuário `readWrite` derruba o segundo deploy (`collMod`). Mudar
`ORDER_RETENTION_DAYS` exige um custom role com `collMod`.

**Rollback:** antes de apagar o usuário antigo, restaurar a URI antiga no Render ou usar Rollback do deploy anotado.

---

## Etapa 2 — Configurar a OpenPix (sandbox primeiro)

**Pré-requisitos:** conta OpenPix/Woovi com ambiente **sandbox**; etapa 1 concluída.

**Configuração:**
1. Sandbox: gerar o **AppID** e anotar a URL base da API do sandbox, conforme a documentação oficial.
2. Obter a **chave pública do webhook** do mesmo ambiente (sandbox e produção têm chaves diferentes).
3. O cadastro do webhook (URL de saída do SAM) fica para a etapa 3.

**Variáveis (backend de homologação):** `PAYMENT_PROVIDER=openpix`, `APP_OPENPIX_BASE_URL`, `APP_OPENPIX_APP_ID`
(segredo), `APP_PAYMENT_ONLINE_CREATION_ENABLED` (manter `false` até a etapa 6) e `APP_PAYMENT_RECOVERY_ENABLED=true`.
**SAM:** `OpenPixWebhookPublicKey`.

**Validação:** `verificar.mjs --ambiente hml` mostra `onlineAvailable=false` com a criação desligada. Ao ligar a
criação: `onlineAvailable=true`.

**Critério de aceite:** a aplicação sobe com o provedor `OPENPIX` (log `PAYMENT_PROVIDER_SELECTION provider=OPENPIX`)
e a disponibilidade segue a chave de criação.

**Riscos:**
- URL `http` não-loopback, AppID ausente ou criação desligada deixam o PIX indisponível. Isso é fail-closed,
  verificado no jar real.
- Na criação de cobrança, erro 500 ou timeout coloca a reserva em **quarentena**. O backend não chama o provedor de
  novo, para não cobrar em dobro, e o cliente vê "Estamos confirmando o seu PIX". Saída: runner `p4-ops`
  (ver "Operação: quarentena").

**Rollback:** esvaziar `PAYMENT_PROVIDER` ou desligar `APP_PAYMENT_ONLINE_CREATION_ENABLED`. O balcão segue normal.

---

## Etapa 3 — Configurar a AWS (stack de homologação)

**Pré-requisitos:** conta AWS de homologação; usuário ou role com permissão para CloudFormation, Lambda, SQS, API
Gateway, CloudWatch Logs, SNS e IAM (criação das roles das funções); SAM CLI; etapa 2 concluída.

**Configuração:**
```bash
sam build -t infra/template.yaml
sam deploy --guided --stack-name pedacinho-pagamentos-hml   # sem --no-confirm-changeset: revise o changeset
```
Parâmetros:
- `OpenPixWebhookPublicKey`: chave do sandbox.
- `ConsumerSpringHmacSecret`: 32+ caracteres; o **mesmo** valor vai em `PAYMENT_EVENTS_HMAC_SECRET` no backend de
  homologação.
- `SpringBaseUrl`: `https://pedacinho-backend-hml.onrender.com`.
- `AlertEmail`.
- `LogRetentionDays`: 14.

Depois: confirmar a assinatura SNS recebida por e-mail e cadastrar a saída `WebhookUrl` como webhook no sandbox da
OpenPix.

**Variáveis:** nenhuma nova no backend além do `PAYMENT_EVENTS_HMAC_SECRET` idêntico ao parâmetro do SAM.

**Validação:**
```bash
WEBHOOK_URL=<WebhookUrl> SQS_QUEUE_URL=<PaymentEventsQueueUrl> SQS_DLQ_URL=<PaymentEventsDlqUrl> \
  node scripts/homologacao/verificar.mjs --ambiente hml
```
Esperado: webhook sem assinatura = 401; fila acessível; DLQ vazia. O evento de teste que a OpenPix envia ao
cadastrar o webhook precisa ser aceito (conferir nos logs da Lambda).

**Critério de aceite:** stack `CREATE_COMPLETE`; alarmes criados e e-mail confirmado; 401 sem assinatura; 200 no
evento de teste da OpenPix.

**Riscos:**
- O segredo HMAC fica em variável de ambiente da Lambda (risco aceito; mover para SSM depois).
- O throttling de 5 rps no API Gateway pode atrasar webhooks sob abuso; a OpenPix reenvia.
- O HMAC v2 (método e caminho na assinatura) exige deploy coordenado: `docs/security/hmac-v2-migration-plan.md`.

**Rollback:** `sam delete --stack-name pedacinho-pagamentos-hml` e remover o webhook na OpenPix.

---

## Etapa 4 — Configurar o ambiente de homologação no Render

**Pré-requisitos:** etapas 1 a 3; a PR #3 mesclada na branch que o Blueprint vai usar.

**Configuração:** Render → New → Blueprint → este repositório → Blueprint Path
`infra/render/render.homologacao.yaml`. Preencher as variáveis `sync: false`. Os nomes dos serviços viram os
subdomínios que os frontends reconhecem; se o Render atribuir outro subdomínio, ajuste `HOMOLOGATION_HOSTNAMES` e
`HOMOLOGATION_BACKEND_HOST` nos `config.js`, os links da landing e a CSP.

**Variáveis (backend `pedacinho-backend-hml`):**

| Variável | Valor |
|---|---|
| `SPRING_PROFILES_ACTIVE` | `prod` (já no Blueprint) |
| `MONGODB_URI` | usuário `pedacinho_hml` |
| `JWT_SECRET` | 64+ caracteres, diferente da produção |
| `PAYMENT_EVENTS_HMAC_SECRET` | igual ao parâmetro do SAM de homologação |
| `CORS_ALLOWED_ORIGINS` | já no Blueprint |
| `OWNER_EMAIL` / `OWNER_PASSWORD` | primeiro deploy; depois remover a senha |
| `PAYMENT_PROVIDER`, `APP_OPENPIX_*`, `APP_PAYMENT_ONLINE_CREATION_ENABLED`, `APP_PAYMENT_RECOVERY_ENABLED` | ver etapa 2 |
| `APP_WHATSAPP_ENABLED`, `WHATSAPP_*`, `APP_WHATSAPP_APP_SECRET`, `APP_WHATSAPP_WEBHOOK_VERIFY_TOKEN` | ver etapa 5 |

**Validação:** `KITCHEN_EMAIL=... KITCHEN_PASSWORD=... node scripts/homologacao/verificar.mjs --ambiente hml --pedido-balcao --fluxo-cozinha`

**Critério de aceite:** todas as checagens aplicáveis OK, incluindo os cabeçalhos dos Static Sites
(`frame-ancestors`/`X-Frame-Options`).

**Riscos:** o plano gratuito dorme, e o primeiro acesso pode levar cerca de 1 minuto. Para testar webhooks, manter o
serviço acordado: a fila tolera cerca de 5 minutos de backend fora antes da DLQ.

**Rollback:** suspender ou apagar os serviços `-hml`. A produção não é afetada.

---

## Etapa 5 — Configurar a Meta WhatsApp

**Pré-requisitos:** conta comercial verificada, número de teste ou definitivo, template `pedido_pronto_retirada`
(idioma `pt_BR`, parâmetros `customer_name` e `order_code`) aprovado.

**Configuração:**
1. Gerar o token permanente (usuário do sistema) e anotar o `phone number id`.
2. App secret e verify token: dois valores diferentes. A aplicação recusa subir se forem iguais.
3. Configurar o webhook da Meta em `https://<backend>/webhooks/whatsapp`, com assinatura dos eventos.

**Variáveis:** `APP_WHATSAPP_ENABLED=true` (**sem ela o aviso fica desligado, mesmo com credenciais**),
`WHATSAPP_PHONE_NUMBER_ID`, `WHATSAPP_ACCESS_TOKEN`, `APP_WHATSAPP_APP_SECRET`, `APP_WHATSAPP_WEBHOOK_VERIFY_TOKEN`.
Opcional: `WHATSAPP_NOTIFICATION_RETENTION_ENABLED` (padrão desligado).

**Validação:**
```bash
WHATSAPP_VERIFY_TOKEN=... TELEFONE_EQUIPE=<celular da equipe> KITCHEN_EMAIL=... KITCHEN_PASSWORD=... \
  node scripts/homologacao/verificar.mjs --ambiente hml --pedido-balcao --fluxo-cozinha
```
O desafio do webhook deve ser devolvido, e o celular da equipe recebe o aviso. Depois, responder "PARAR" e conferir
o opt-out.

**Critério de aceite:** mensagem recebida no celular da equipe; segundo aviso recusado sem confirmação; opt-out
respeitado.

**Riscos:**
- Template reprovado ou pausado: o aviso falha, a cozinha vê o erro e o pedido segue normal.
- Só mandar para números da equipe na homologação.

**Rollback:** `APP_WHATSAPP_ENABLED=false`.

---

## Etapa 6 — Executar a homologação E2E real

**Pré-requisitos:** etapas 1 a 5 em homologação; `APP_PAYMENT_ONLINE_CREATION_ENABLED=true` **no backend de
homologação**.

**Roteiro:**
```bash
CONFIRMO_COBRANCA_SANDBOX=SIM KITCHEN_EMAIL=... KITCHEN_PASSWORD=... WEBHOOK_URL=... SQS_QUEUE_URL=... SQS_DLQ_URL=... \
  node scripts/homologacao/verificar.mjs --ambiente hml --cobranca-pix --relatorio hml-$(date +%F).json
```
Depois, manualmente, registrando horário, código do pedido, `paymentId` e um print de cada cenário:

| # | Cenário | Esperado |
|---|---|---|
| 1 | Pedido online no Customer App (celular real) | Tela do PIX Copia e Cola, sem redirecionamento |
| 2 | Pagar no simulador do sandbox | Cozinha recebe o ticket em segundos, uma única vez |
| 3 | Cozinha: preparar, marcar como pronto e avisar | WhatsApp no celular da equipe |
| 4 | Reenviar o mesmo webhook pelo painel da OpenPix | Nada muda (`DUPLICATE`) |
| 5 | Deixar uma cobrança expirar | Pedido não vai para a cozinha |
| 6 | Pagar depois da expiração (se o sandbox permitir) | Pagamento registrado para revisão, sem liberar o pedido sozinho |
| 7 | `DELETE` de cobrança ativa seguido de consulta | Comportamento conferido (o código é conservador com 404) |
| 8 | Backend de homologação suspenso por 2 min durante um pagamento | Reentrega da SQS; nada na DLQ |
| 9 | Backend suspenso por mais de 6 min | Mensagem na DLQ, alarme por e-mail, reconciliação ou redrive confirma uma vez |
| 10 | Dados exigidos do pagador e tarifas da conta de produção | Conferidos com a OpenPix |

**Critério de aceite:** cenários 1 a 9 com evidência; 10 confirmado por escrito.

**Riscos:** confundir sandbox com produção. O script recusa cobrança em `--ambiente prod`.

**Rollback:** `APP_PAYMENT_ONLINE_CREATION_ENABLED=false` em homologação.

---

## Etapa 7 — Revisar os gates de produção

Checklist (todas as linhas com evidência):

- [ ] CI verde no head das PRs #1, #2 e #3 (suíte completa, MongoDB, `reservation-it`, `mongo-it`, frontends e
      Lambdas, `infra`, `e2e-local`)
- [ ] Etapa 1: credencial rotacionada; usuário antigo apagado **com aprovação**
- [ ] Etapa 6: homologação com evidências
- [ ] Variáveis de produção revisadas (tabela abaixo), sem nenhum valor de homologação
- [ ] `CORS_ALLOWED_ORIGINS` de produção sem `localhost`
- [ ] Headers dos 4 Static Sites de produção configurados no painel (os mesmos do Blueprint de homologação)
- [ ] Alarmes SNS confirmados
- [ ] Plano de rollback lido por quem estará de plantão

| Variável (backend de produção) | Valor no go-live |
|---|---|
| `SPRING_PROFILES_ACTIVE` | `prod` |
| `MONGODB_URI` | usuário novo da etapa 1 |
| `JWT_SECRET`, `PAYMENT_EVENTS_HMAC_SECRET` | segredos de produção (HMAC igual ao SAM de produção) |
| `CORS_ALLOWED_ORIGINS` | as 3 origens de produção |
| `PAYMENT_PROVIDER` | vazio até a etapa 10 |
| `APP_PAYMENT_ONLINE_CREATION_ENABLED` | `false` até a etapa 10 |
| `APP_PAYMENT_RECOVERY_ENABLED` | `true` junto com o provedor (sem ela, webhook perdido só se resolve com a tela do cliente aberta) |
| `APP_WHATSAPP_ENABLED` + credenciais | `true` quando o template de produção estiver aprovado |

**Critério de aceite:** todas as caixas marcadas. **Rollback:** não se aplica (etapa de decisão).

---

## Etapa 8 — Autorizar os merges e deploys restantes, na ordem segura

Verificações do painel, dados e rollback detalhados: `PRE-MERGE-PRS-1-2-3.md`.

Ordem (cada merge só com o CI verde no head):

1. **PR #3 → `claude/gracious-davinci-8no63c`** (base da PR #3). Fast-forward; a PR #2 passa a conter tudo.
2. **PR #2 → `integration/c2-clean`**. Isso atualiza a PR #1 e dispara o CI nela.
3. **PR #1 → `master`** com "Create a merge commit", depois do CI verde no novo head da PR #1.
4. Deploy do backend de produção (Render) a partir da `master`, com `PAYMENT_PROVIDER` vazio.
5. Deploy dos 4 Static Sites de produção.
6. `sam deploy` do stack de produção (chave pública da OpenPix **de produção**) e cadastro do webhook de produção.

**Validação:** `node scripts/homologacao/verificar.mjs --ambiente prod` (somente leitura).

**Critério de aceite:** CI verde na `master`; verificação de produção sem falhas; `onlineAvailable=false`.

**Riscos:** a `master` atual (`9f17f05`) está vermelha e o serviço em produção pode estar rodando uma versão
anterior. O merge da PR #1 traz 135+ commits de uma vez. Por isso o deploy entra com o PIX desligado.

**Rollback:** `git revert -m 1 <merge commit>` na `master` e Render → Rollback para o deploy anterior.

---

## Etapa 9 — Smoke tests pós-deploy

```bash
node scripts/homologacao/verificar.mjs --ambiente prod --relatorio prod-$(date +%F).json
KITCHEN_EMAIL=... KITCHEN_PASSWORD=... node scripts/homologacao/verificar.mjs --ambiente prod
```
Complemento manual: abrir o Customer App no celular, montar um pedido **de balcão** de teste e cancelar na cozinha;
conferir o painel da cozinha no computador do restaurante.

**Critério de aceite:** nenhuma falha; tempo de resposta normal depois de aquecido.
**Rollback:** Render → Rollback.

---

## Etapa 10 — Autorizar a ativação do PIX

Somente com a sua autorização explícita, em horário de baixo movimento:

1. Produção: `PAYMENT_PROVIDER=openpix`, `APP_OPENPIX_BASE_URL` (produção), `APP_OPENPIX_APP_ID` (produção) e
   `APP_PAYMENT_RECOVERY_ENABLED=true`, **com `APP_PAYMENT_ONLINE_CREATION_ENABLED=false`**. O deploy deve mostrar
   `PAYMENT_ONLINE_AVAILABILITY ... available=false`.
2. Ligar `APP_PAYMENT_ONLINE_CREATION_ENABLED=true`.

**Validação:** `verificar.mjs --ambiente prod` com `onlineAvailable=true`.

**Riscos:** a primeira cobrança real é dinheiro real. Este script nunca cria cobrança em produção.

**Rollback:** `APP_PAYMENT_ONLINE_CREATION_ENABLED=false`. O balcão continua, e as cobranças já criadas seguem pela
reconciliação.

---

## Etapa 11 — Monitorar o primeiro pedido e pagamento reais

1. Uma pessoa da equipe faz um pedido online de **valor baixo** pelo celular e paga com o próprio banco.
2. Conferir, em ordem:
   - ticket na cozinha em segundos;
   - no Render, `INTERNAL_PAYMENT_EVENT_RECEIVED` e `APPLIED`;
   - na AWS, invocação das duas Lambdas, fila vazia e DLQ vazia;
   - status `PAID` na tela do cliente;
   - aviso de WhatsApp, se ligado.
3. Acompanhar o primeiro turno com o PIX aberto: alarmes, DLQ, `PAYMENT_RECOVERY_CYCLE ... falhas` e `5xx`.

**Critério de aceite:** um dia de operação sem DLQ, sem 5xx e sem pagamento preso em `PENDING` além do prazo.

**Rollback:** desligar a criação (etapa 10).

---

## Etapa 12 — Registrar a versão final

1. Criar a tag na `master` (`v1.2.0`) e o release com o link das PRs e dos relatórios
   `prod-*.json` e `hml-*.json`.
2. Atualizar `PEDACINHO_DE_MARIA_ROADMAP_FINAL.md` com data, versão, commit e evidências.
3. Trocar a versão do `pom.xml` de `1.2.0-rc.1` (release candidate, ver
   `docs/operations/RELEASE-CANDIDATE.md`) para `1.2.0`, via PR, antes de criar a tag.

**Critério de aceite:** tag publicada e roadmap atualizado.

---

## Operação: pagamento em quarentena

Quando acontece: a criação da cobrança terminou em erro ou timeout. O cliente vê "Estamos confirmando o seu PIX" e o
backend não chama a OpenPix de novo.

Onde rodar: no Shell do serviço no Render (planos pagos) ou numa máquina autorizada com o jar da mesma versão e as
variáveis de produção (`MONGODB_URI`, `JWT_SECRET`, `PAYMENT_EVENTS_HMAC_SECRET`, `PAYMENT_PROVIDER`,
`APP_OPENPIX_BASE_URL`, `APP_OPENPIX_APP_ID`) exportadas no shell, nunca em arquivo versionado. `--server.port=0`
evita disputar a porta do serviço. O runner executa uma ação e encerra.

```bash
java -jar app.jar --spring.profiles.active=prod,p4-ops --server.port=0 --p4.action=inspect --p4.paymentId=<id>
# se a OpenPix mostra a cobrança: adoção (consulta o provedor; sem cobrança nova)
java -jar app.jar --spring.profiles.active=prod,p4-ops --server.port=0 --p4.action=adopt --p4.paymentId=<id> --p4.chargeId=<id> --p4.confirm=ESCREVER
```

A cobrança adotada **não é reapresentada ao cliente**:
- se estiver paga, vira `PAID` e o pedido vai para a cozinha uma única vez;
- se não estiver paga, é encerrada pela reconciliação.

O cliente faz um novo pedido ou paga no balcão. Comportamento comprovado no E2E local.

Recomendação (decisão de produto, **não implementada**): a OpenPix é idempotente por `correlationID` com
`return_existing=true`. Isso permitiria repetir a criação com segurança e reduzir a quarentena. Mudar a política de
criação (`app.payment.creation.replay-window`) é mudança de contrato financeiro: exige ADR, testes e confirmação no
sandbox (etapa 6, cenário 7).
