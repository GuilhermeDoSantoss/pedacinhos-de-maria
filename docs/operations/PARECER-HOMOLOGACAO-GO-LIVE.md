# Homologação E2E e parecer de go-live — 1.2.0-rc.1

Atualizado em 16/12/2026, com a `master` em `b7d9a1d`.

Este documento separa o que foi **comprovado no ambiente local** (componentes reais, OpenPix e Meta simuladas) do
que ainda precisa ser **homologado com os serviços reais**. Nenhum cenário real foi executado: Atlas (rotação),
OpenPix, AWS, Render de homologação e Meta ainda não estão configurados. Nenhuma cobrança real foi feita, e nenhuma
variável de produção foi alterada.

**Parecer: NO-GO para ativar o PIX online.** **GO para continuar operando com pedidos de balcão**, como hoje.
Detalhes na seção 3.

## 1. Os 18 cenários

Legenda: **Local** = comprovado no E2E local do CI ([execução 49202290727](https://github.com/GuilhermeDoSantoss/pedacinhos-de-maria/actions/runs/49202290727), 77/77).
**Real** = situação com os serviços reais.

| # | Cenário | Local (teste E2E que comprova) | Real | Depende de |
|---|---|---|---|---|
| 1 | Customer App em funcionamento | Comprovado: pedido completo no celular, sem duplo envio, sem violação de CSP nem asset quebrado | Produção no ar segundo o proprietário; console e smoke a registrar | Proprietário (smoke `--ambiente prod`) |
| 2 | Backend saudável (`/actuator/health`) | Comprovado: smoke HTTP do jar no perfil `prod` | Keep-alive do GitHub Actions: 4/4 em 15/12/2026 ([execução 49551326887](https://github.com/GuilhermeDoSantoss/pedacinhos-de-maria/actions/runs/49551326887)); health detalhado a registrar | Proprietário |
| 3 | Conexão com o MongoDB Atlas | Comprovado com MongoDB 7 descartável | **Pendente:** rotação da credencial e usuário `readWrite` | Atlas (etapa 1) |
| 4 | Criação de pedido | Comprovado: pedido online persiste com total correto, aguarda pagamento e não aparece para a cozinha | Pendente em homologação | Render hml (etapa 4) |
| 5 | Cobrança PIX no sandbox | Comprovado com provedor simulado: Copia e Cola, valor em centavos exatos, sem URL de redirecionamento | **Pendente** | OpenPix sandbox (etapa 2) |
| 6 | PIX Copia e Cola exibido ao cliente | Comprovado: tela do PIX no próprio app, sem redirecionamento | Pendente com código real da OpenPix | Etapas 2 e 4 |
| 7 | Confirmação de pagamento pela OpenPix | Comprovado com evento simulado e assinado | **Pendente** | Etapas 2 e 3 |
| 8 | Webhook pelo API Gateway da AWS | Componente da Lambda testado localmente (sem API Gateway) | **Pendente:** stack não implantada | AWS (etapa 3) |
| 9 | Assinatura RSA e HMAC | Comprovado: sem assinatura, forjada ou corpo adulterado → 401; HMAC errado ou timestamp antigo (replay) → 401 | Pendente com a chave pública real da OpenPix | Etapas 2 e 3 |
| 10 | Lambdas e SQS | Comprovado com as duas Lambdas reais e ElasticMQ | **Pendente** na AWS | Etapa 3 |
| 11 | Atualização do pedido no backend | Comprovado: webhook assinado → Lambdas → backend libera o pedido uma vez | Pendente | Etapas 2 a 4 |
| 12 | Cozinha recebendo pelo WebSocket | Comprovado: cozinha no desktop recebe o pedido pago pelo STOMP | Pendente em homologação | Etapa 4 |
| 13 | Pedido marcado como READY | Comprovado: cozinha prepara, marca READY e o cliente acompanha | Pendente em homologação | Etapa 4 |
| 14 | Notificação por WhatsApp | Comprovado com a Meta simulada: só com consentimento, sem duplicar, opt-out respeitado | **Pendente** | Meta (etapa 5) |
| 15 | Eventos duplicados e idempotência | Comprovado: mesmo webhook 4 vezes libera uma vez; `Idempotency-Key` não duplica pedido | Pendente com reenvio real da OpenPix | Etapas 2 e 3 |
| 16 | Timeouts, retries e expiração | Comprovado: SQS reentrega com backend fora; timeout na consulta não confirma às cegas; expirado não libera | Pendente; cold start real do Render a observar | Etapas 2 a 4 |
| 17 | DLQ e recuperação | Comprovado: evento não verificado vai à DLQ; redrive confirma uma vez; agendador recupera webhook perdido | Pendente; alarme da DLQ a receber por e-mail | Etapa 3 |
| 18 | Reconciliação de pagamentos | Comprovado: quarentena paga → PAID uma vez; não paga → encerrada sem entregar o PIX | Pendente; runner `p4-ops` a testar em homologação | Etapas 2 a 4 |

**Resultado:** 18 de 18 comprovados localmente; 0 de 18 homologados com os serviços reais. Os cenários 1 e 2 têm
evidência parcial de produção (proprietário e keep-alive), mas sem o smoke formal.

Como executar a homologação real: `FINALIZACAO-PROJETO.md`, etapa 6, com
`node scripts/homologacao/verificar.mjs --ambiente hml --pedido-balcao --fluxo-cozinha --cobranca-pix --relatorio hml-AAAAMMDD.json`.
Os cenários que dependem de um pagamento real no sandbox (5 a 11, 15 e 16) são feitos à mão, com o registro pedido
na etapa 6.

## 2. Serviços externos ainda não configurados

Ordem obrigatória. Cada etapa tem pré-requisitos, variáveis (sem valores), validação, critério de aceite, riscos e
rollback em [`FINALIZACAO-PROJETO.md`](FINALIZACAO-PROJETO.md).

| Ordem | Serviço | O que falta | Quem faz |
|---|---|---|---|
| 1 | MongoDB Atlas | Criar usuário novo só com `readWrite`, trocar `MONGODB_URI` no Render, validar e só então revogar o usuário antigo ([runbook](../security/mongodb-atlas-credential-rotation.md)) | Proprietário, no painel do Atlas e do Render |
| 2 | OpenPix | Conta sandbox, AppID e chave pública do webhook | Proprietário |
| 3 | AWS | `sam deploy` da stack de homologação, assinatura dos alarmes por e-mail | Proprietário, com apoio da engenharia |
| 4 | Render (homologação) | Ambiente pelo Blueprint `infra/render/render.homologacao.yaml` | Proprietário |
| 5 | Meta WhatsApp | Número de teste, modelo de mensagem aprovado e webhook | Proprietário |

Nenhum segredo deve ser colado em conversa, issue ou PR: os valores vão direto para o painel de cada serviço.

## 3. Gates de produção

| Gate | Situação | Bloqueia o PIX? |
|---|---|---|
| CI da `master` verde | **OK**, `b7d9a1d`, 2.410 testes | — |
| Código com as regras de pagamento comprovadas | **OK**, testes de regra de negócio e E2E | — |
| PIX desligado em produção até a autorização | **OK** (`PAYMENT_PROVIDER` vazio) | — |
| Credencial antiga do Atlas revogada | **Pendente** | Sim |
| Homologação real dos 18 cenários | **Pendente** (0/18) | Sim |
| AWS implantada, com alarmes testados e chegando a quem responde | **Pendente** | Sim |
| `APP_PAYMENT_RECOVERY_ENABLED=true` em produção | **Pendente** | Sim |
| Runner `p4-ops` testado em homologação | **Pendente** | Sim |
| DLQ de homologação vazia ou explicada | **Pendente** | Sim |
| Rollback do PIX ensaiado | **Pendente** | Sim |
| Smoke de produção registrado (health, console, `prod-smoke.json`) | **Pendente** | Sim |
| Autorização explícita e por escrito do responsável | **Pendente** | Sim |

**Parecer: NO-GO** para ativar o PIX online. São 9 gates bloqueantes pendentes, e todos dependem de configuração
externa ou de autorização; nenhum depende de mudança de código.

**GO** para manter a produção como está (pedidos de balcão, PIX desligado). Essa configuração não depende de nenhum
dos gates acima. A rotação da credencial do Atlas é recomendada o quanto antes, independentemente do PIX.

O parecer muda para **GO condicional** quando a homologação real estiver aprovada e restarem apenas a autorização e o
primeiro pagamento acompanhado. Muda para **GO** depois do primeiro pagamento real conferido.

## 4. Procedimento de ativação do PIX (só depois de todos os gates)

Resumo das etapas 10 e 11 de `FINALIZACAO-PROJETO.md` e de `RELEASE-CANDIDATE.md` §11. **Não execute sem
autorização explícita.**

1. Fora do horário de pico, no painel do Render (produção): `PAYMENT_PROVIDER=openpix`, credenciais de produção da
   OpenPix, `APP_PAYMENT_ONLINE_CREATION_ENABLED=true` e `APP_PAYMENT_RECOVERY_ENABLED=true`. Anotar o deploy atual
   antes de salvar.
2. Depois do deploy: health `UP` e `onlineAvailable=true` na consulta de disponibilidade de pagamento.
3. Uma pessoa da equipe faz **um** pedido online de valor baixo e paga com o próprio PIX.
4. Conferir: pedido na cozinha como "Pago online · PIX", pagamento `PAID` no MongoDB, invocação das duas Lambdas,
   fila e DLQ vazias, cliente vê "pago".
5. Acompanhar o primeiro turno: alarmes, DLQ, respostas 5xx e pagamentos presos em `PENDING`.

## 5. Plano de rollback

| Situação | Ação | Efeito |
|---|---|---|
| Problema no PIX em produção | `APP_PAYMENT_ONLINE_CREATION_ENABLED=false` (ou `PAYMENT_PROVIDER` vazio) e deploy | Online indisponível; balcão continua; pagamentos já criados continuam sendo confirmados |
| Deploy novo com erro (health fora de `UP` em 10 min, 5xx, login falhando) | Render → Rollback para o deploy anotado | Imediato; dados compatíveis com a versão anterior |
| Mensagens acumulando na DLQ | Não reprocessar às cegas: investigar a causa e só então fazer o redrive (o backend confirma uma única vez) | Nenhum pedido liberado sem pagamento verificado |
| Pagamento em quarentena | Runner `p4-ops`: `inspect` só lê; `adopt` exige confirmação explícita | Nunca cobra duas vezes |
| Credencial nova do Atlas falhando | Voltar `MONGODB_URI` para a anterior enquanto ela ainda não foi revogada | Por isso a revogação é o último passo |
| Código com defeito já na `master` | `git revert -m 1 <merge>` via PR | Remove a mudança sem reescrever o histórico |
