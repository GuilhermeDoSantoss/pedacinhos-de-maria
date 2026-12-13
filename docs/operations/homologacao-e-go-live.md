# Homologação E2E (Fase 6) e Go-live (Fase 7) — preparação (HISTÓRICO)

> Substituído por `FINALIZACAO-PROJETO.md` (13/12/2026), que corrige pontos deste rascunho: `APP_WHATSAPP_ENABLED`,
> `APP_PAYMENT_RECOVERY_ENABLED`, papel do usuário do Atlas, ambiente de homologação e verificações automatizadas.

Documento de preparação. **Nada aqui foi executado contra provedores reais.** As fases só começam depois do gate da
Fase 1 (PR #1 aprovada e com merge autorizado, credencial do Atlas rotacionada).

## 1. Pré-requisitos externos (bloqueios atuais)

| # | Dependência | Situação em 13/12/2026 | Quem executa |
|---|---|---|---|
| E1 | Credencial do Atlas rotacionada (`docs/security/mongodb-atlas-credential-rotation.md`) | Pendente | Proprietária (conta Atlas) |
| E2 | Ambiente de homologação separado da produção: backend no Render + banco/base de homologação | **Inexistente**. Os frontends só reconhecem o backend de produção (`pedacinho-de-maria.onrender.com`). | Proprietária (Render) + engenharia (config dos frontends) |
| E3 | Conta OpenPix/Woovi **sandbox**: AppID e chave pública do webhook do mesmo ambiente | Pendente | Proprietária |
| E4 | Conta AWS de homologação, usuário/role para `sam deploy`, e-mail de alarmes | Pendente | Proprietária |
| E5 | Meta WhatsApp Cloud API: número, template `pedido_pronto_retirada` aprovado, token, `phone number id`, app secret, verify token | Pendente | Proprietária |
| E6 | Secret scanning / push protection no GitHub e proteção da branch `master` | Não verificável com o acesso desta automação | Admin do repositório |

Sem E2, a homologação "real" teria de ser feita contra a produção com o PIX ainda desligado para o público — não
recomendado. Recomendação: criar um segundo serviço no Render (`pedacinho-backend-hml`) com banco separado
(`pedacinho_hml`) e usuário Atlas próprio, e testar os frontends com a URL do backend de homologação.

## 2. Variáveis por ambiente

| Variável | Backend (Render) | Obrigatória | Observação |
|---|---|---|---|
| `SPRING_PROFILES_ACTIVE` | `prod` | Sim | Também em homologação: o perfil `prod` desliga Swagger e simulação |
| `MONGODB_URI` | segredo | Sim | Usuário Atlas exclusivo por ambiente |
| `JWT_SECRET` | segredo | Sim | 64+ caracteres aleatórios; diferente por ambiente |
| `PAYMENT_EVENTS_HMAC_SECRET` | segredo | Sim | Igual ao parâmetro `ConsumerSpringHmacSecret` do SAM do mesmo ambiente; 32+ caracteres |
| `CORS_ALLOWED_ORIGINS` | lista | Sim | Só as origens HTTPS do Customer App, Kitchen e Admin daquele ambiente |
| `OWNER_EMAIL` / `OWNER_PASSWORD` / `OWNER_NAME` | segredo | Primeiro deploy | Remover `OWNER_PASSWORD` do painel depois que a conta existir |
| `PAYMENT_PROVIDER` | vazio → `openpix` | Não | Ligar só na etapa 4 do go-live |
| `APP_OPENPIX_BASE_URL` / `APP_OPENPIX_APP_ID` | segredo | Com PIX | Sandbox em homologação, produção em produção |
| `APP_PAYMENT_ONLINE_CREATION_ENABLED` | `false` → `true` | Não | Último interruptor do PIX |
| `WHATSAPP_PHONE_NUMBER_ID` / `WHATSAPP_ACCESS_TOKEN` | segredo | Com WhatsApp | |
| `APP_WHATSAPP_APP_SECRET` / `APP_WHATSAPP_WEBHOOK_VERIFY_TOKEN` | segredo | Com webhook da Meta | Não constam no `render.yaml`; criar à mão |

SAM (`infra/template.yaml`): `OpenPixWebhookPublicKey`, `ConsumerSpringHmacSecret` (NoEcho), `SpringBaseUrl`,
`AlertEmail`, `LogRetentionDays`.

## 3. Roteiro de homologação E2E (executar em homologação, nunca com mock)

Registrar para cada cenário: data/hora, ambiente, IDs (pedido, `paymentId`, `correlationID`), print/log, resultado.
Status: GREEN só com evidência do ambiente real.

| # | Cenário | Evidência esperada |
|---|---|---|
| 1 | Pedido online no Customer App | `POST /api/v1/orders` 201, pedido `AWAITING_PAYMENT` |
| 2 | Cobrança PIX criada | Log `OPENPIX` com `correlationID = paymentId`; cobrança visível no painel sandbox |
| 3 | Copia e Cola na própria página | BR Code exibido, sem redirecionamento, prazo coerente com `expiresDate` |
| 4 | Pagamento no sandbox | Cobrança `COMPLETED` no painel OpenPix |
| 5 | API Gateway recebe | Access log/métrica da HTTP API |
| 6 | Webhook Lambda valida RSA-SHA256 | Log de aceitação; teste negativo com corpo alterado → 401 |
| 7 | Mensagem na SQS | Métrica `NumberOfMessagesSent` |
| 8 | Consumer Lambda processa | Log com status 2xx do Spring |
| 9 | Spring valida HMAC, idempotência e confirma | `INTERNAL_PAYMENT_EVENT_RECEIVED`, consulta autenticada à OpenPix, pagamento `APPROVED` |
| 10 | Kitchen recebe via WebSocket | Pedido aparece sem recarregar a página |
| 11 | Cozinha muda para `READY` | `PATCH` 200 e evento STOMP |
| 12 | WhatsApp ao cliente com consentimento | Mensagem recebida no número da equipe; status de entrega registrado |
| 13 | Robustez | Reenvio do mesmo webhook → `DUPLICATE`; pagamento após expiração; evento fora de ordem; backend parado → retries e DLQ após 5 recebimentos; alarme de DLQ chega por e-mail |
| 14 | Segurança e recuperação | Webhook sem assinatura → 401; `/internal/payments/**` sem HMAC → 401; cozinha sem token → 401; reinício do backend no meio do fluxo → recuperação pelo `PaymentRecoveryScheduler` |

## 4. Go-live — plano em etapas

| Etapa | Ação | Critério para avançar | Rollback |
|---|---|---|---|
| 0 | Merge autorizado da PR #1 (merge commit) | CI verde no commit de merge | `git revert -m 1 <merge>` |
| 1 | Deploy do backend com `PAYMENT_PROVIDER` vazio | Smoke da seção 5 verde | Render → Rollback para o deploy anterior |
| 2 | Deploy dos 4 Static Sites | Páginas carregam, CORS sem erro no console | Rollback do Static Site |
| 3 | Operação só com balcão por 1 serviço (almoço) | Zero erro 5xx, cozinha recebe pedidos | — |
| 4 | `sam deploy` de produção; cadastrar `WebhookUrl` na OpenPix produção | Evento de teste da OpenPix aceito (200) | `sam delete` / remover webhook |
| 5 | `PAYMENT_PROVIDER=openpix` + credenciais, **`APP_PAYMENT_ONLINE_CREATION_ENABLED=false`** | Availability `onlineAvailable=false`; reconciliação de cobranças antigas sem erro | Esvaziar `PAYMENT_PROVIDER` |
| 6 | `APP_PAYMENT_ONLINE_CREATION_ENABLED=true` em horário de baixo movimento; 1 pedido real de valor baixo pago pela equipe | Fluxo 1–11 completo em produção | Voltar a variável para `false` (pedidos de balcão seguem) |
| 7 | Liberação ao público | 1 dia sem DLQ, sem 5xx, sem pagamento preso em `PENDING` | Igual à etapa 6 |

## 5. Smoke pós-deploy

```bash
BASE=https://pedacinho-de-maria.onrender.com
curl -fsS "$BASE/actuator/health"                      # {"status":"UP"}
curl -fsS "$BASE/api/v1/payments/availability"         # onlineAvailable conforme a etapa
curl -s -o /dev/null -w '%{http_code}\n' "$BASE/api/v1/menu"            # 200
curl -s -o /dev/null -w '%{http_code}\n' "$BASE/api/v1/kitchen/orders"  # 401
curl -s -o /dev/null -w '%{http_code}\n' "$BASE/swagger-ui/index.html"  # 404 em prod
```

## 6. Monitoramento e alertas

| Sinal | Fonte | Ação |
|---|---|---|
| DLQ com 1+ mensagem | Alarme `DlqNotEmptyAlarm` (SNS e-mail) | Ler a mensagem, corrigir a causa, reprocessar manualmente |
| 5xx no webhook | Alarme `WebhookServerErrorAlarm` | Verificar chave pública e permissões SQS |
| Backend fora | Keep-alive do GitHub Actions falhando; health do Render | Ver logs do Render; rollback se for deploy recente |
| Pagamento preso | Logs `PAYMENT_RECOVERY*` / `RECONCILIATION*` | Conferir no painel da OpenPix |
| Falha de autenticação no banco | Logs `Authentication failed` | Ver rotação da credencial |

Lacuna conhecida: o backend não tem alerta próprio (APM/uptime externo). Recomendado: monitor de uptime gratuito em
`/actuator/health` com alerta por e-mail.

## 7. Checklist de liberação

- [ ] Credencial do Atlas rotacionada e a antiga revogada (validação do passo 6 do runbook)
- [ ] PR #1 com merge autorizado; CI verde no commit de merge
- [ ] Variáveis da seção 2 conferidas no Render (sem valores de homologação em produção)
- [ ] `CORS_ALLOWED_ORIGINS` sem `localhost`
- [ ] `OWNER_PASSWORD` removida do painel após a criação da conta
- [ ] Homologação E2E: cenários 1–14 com evidência
- [ ] Alarmes SNS confirmados por e-mail
- [ ] Plano de rollback lido por quem estará de plantão no dia
