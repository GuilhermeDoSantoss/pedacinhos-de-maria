# Release candidate 1.2.0-rc.1

Versão candidata do Pedacinhos de Maria: o código que vai para a homologação com os provedores reais e, depois dela,
vira a versão `1.2.0`. Este documento diz o que a versão contém, o que está comprovado, o que ainda não está, como
verificar a produção e como promover a versão.

**Não é a versão de go-live.** Nenhuma tag definitiva deve ser criada antes da homologação real
(`docs/operations/FINALIZACAO-PROJETO.md`, etapas 1 a 7). A ativação do PIX em produção e o primeiro pagamento real
dependem de aprovação explícita do responsável.

Atualizado em 16/12/2026, com a `master` em `b7d9a1d`. Notas de versão: [`RELEASE-NOTES-1.2.0-rc.1.md`](RELEASE-NOTES-1.2.0-rc.1.md).
Parecer de homologação e go-live: [`PARECER-HOMOLOGACAO-GO-LIVE.md`](PARECER-HOMOLOGACAO-GO-LIVE.md).

## 1. Conteúdo

| Origem | O que trouxe |
|---|---|
| PR #1 | Integração principal: pagamentos (OpenPix, PIX Copia e Cola), Lambdas, SQS/DLQ, WhatsApp |
| PR #2 | Correções de segurança da Fase 1 (sessão STOMP expira com o JWT, CSP nos frontends, auditoria de segredos e logs) |
| PR #3 | Suíte E2E local, validação de infraestrutura, scripts de homologação, roteiro de go-live, índices TTL sem `collMod` desnecessário (pré-requisito do usuário `readWrite` no Atlas) |
| PR #4 | Hotfix do carregamento infinito do Customer App |
| PR #5 | Favicon (rosa) nos quatro frontends |
| PR #6 | Regras de negócio de pagamento comprovadas por teste, acessibilidade, robustez do WebSocket, este release candidate |
| PR #7 | Spring Boot 3.3.13 → 3.5.16 |
| PR #8 | README em português, capturas de tela, vídeo de demonstração, verificação automática do README |
| PR #9 | CI: novas tentativas quando o Maven Central responde 429 |
| PR de vídeo e release | Vídeo com legendas de narração, SRT, roteiro, notas de versão e parecer de go-live |

Versão no `pom.xml`: `1.2.0-rc.1`. As PRs #1 a #9 estão mescladas na `master`.

## 2. O que está comprovado

Fonte de verdade: o CI da `master` no commit `b7d9a1d`, em 14/12/2026
([execução 49202290727](https://github.com/GuilhermeDoSantoss/pedacinhos-de-maria/actions/runs/49202290727)), cinco
jobs verdes, **2.410 testes aprovados e nenhuma falha**.

| Camada | Testes | O que é real | O que é simulado |
|---|---|---|---|
| Backend Java (unitários e integração) | 1.615 | Spring, MongoDB 7 descartável, HTTP, STOMP | Provedores externos |
| `PaymentReservationMongoIT` | 14 | MongoDB | — |
| Smoke HTTP no perfil `prod` | 1 job | Jar real contra MongoDB descartável | Provedores externos |
| Customer App | 187 | Módulos JavaScript reais | DOM e rede |
| Kitchen Dashboard | 250 | Módulos JavaScript reais | DOM e rede |
| Admin | 59 | Módulos JavaScript reais | DOM e rede |
| Landing | 27 | Módulos JavaScript reais | DOM |
| Imports e favicon | 4 + 12 | Arquivos publicados | Nada |
| Lambda de webhook | 84 | Código da Lambda, RSA-SHA256 | AWS |
| Lambda consumer | 81 | Código da Lambda, HMAC | AWS e backend |
| Infraestrutura | `cfn-lint`, `sam build`, smoke dos handlers | Template SAM | Conta AWS |
| E2E local | 77 | Jar do backend, MongoDB, SQS (ElasticMQ), as duas Lambdas, WebSocket, Chromium | **OpenPix e Meta** |

O mesmo E2E local também rodou fora do CI sobre o código da `master` (Spring Boot 3.5.16): 77 de 77, incluindo os
quatro pedidos de balcão (dinheiro, PIX presencial, crédito e débito) gravados como `RECEIVED`, entregues à cozinha
pelo STOMP, sem documento em `payments` e sem chamada ao provedor.

Regras de negócio de pagamento e os testes de cada uma: `docs/business-rules/REGRAS-DE-PAGAMENTO.md`.

## 3. O que não está comprovado

**Produção.** A automação de desenvolvimento não tem acesso de rede ao Render. O proprietário confirmou que o
backend com o commit mais recente foi publicado e que os sites funcionam; as evidências da seção 9 ainda precisam
ser registradas.

**Provedores reais.** O E2E local usa a OpenPix e a Meta simuladas. Ainda dependem de homologação com contas reais:

- cobrança PIX criada e paga no sandbox da OpenPix, com o webhook real chegando pelo API Gateway;
- as Lambdas, a fila e a DLQ numa conta AWS (`sam deploy` de homologação);
- o backend e os frontends num ambiente de homologação do Render;
- o aviso de pedido pronto chegando a um celular pela API da Meta.

## 4. Configuração de produção esperada com esta versão

| Variável | Valor | Efeito |
|---|---|---|
| `PAYMENT_PROVIDER` | vazio | PIX online indisponível; pedidos de balcão funcionam |
| `APP_PAYMENT_ONLINE_CREATION_ENABLED` | ausente ou `false` | Nenhuma cobrança é criada |
| `APP_PAYMENT_SIMULATION_ALLOWED` | ausente | O gateway simulado é recusado em produção de qualquer forma |
| `APP_ORDER_PICKUP_POLICY_START_AT` | **ausente** | Com ela, a aplicação não sobe em produção (proteção do horário) |
| `PAYMENT_EVENTS_HMAC_SECRET`, `JWT_SECRET`, `MONGODB_URI`, `CORS_ALLOWED_ORIGINS` | definidos | Obrigatórios para subir |

## 5. Riscos remanescentes

| Risco | Situação | Tratamento |
|---|---|---|
| Credencial antiga do MongoDB Atlas exposta no histórico | Aberto, depende do dono da conta | `docs/security/mongodb-atlas-credential-rotation.md` (primeira etapa manual) |
| Spring Boot 3.5 fora do suporte gratuito desde 06/2026 | Aberto | A 3.3 foi substituída pela 3.5.16 (PR #7). A migração para 4.x fica planejada para depois do go-live |
| HMAC v2 entre Lambda e backend | Não executado, de propósito | Exige deploy coordenado: `docs/security/hmac-v2-migration-plan.md` |
| JWT da cozinha não é revogável antes de expirar (1 h) | Aceito | Expiração curta; sessão STOMP encerra junto com o token |
| Pagamento em quarentena exige ação manual (`p4-ops`) | Aceito | Seguro (nunca cobra duas vezes); roteiro em `FINALIZACAO-PROJETO.md` |
| Avisos de dependência só de teste (Jest 29, 19 moderados por Lambda) | Aceito | Não vão para produção (`npm audit --omit=dev` = 0); o Jest 30 não elimina os avisos |
| Acessibilidade: 5 avisos moderados de ordem de títulos (h1 seguido de h3) no cardápio e no admin | Aberto, baixo | Não é falha da WCAG nem bloqueia teclado ou leitor de tela; trocar o nível do título exige conferir o visual |
| Customer App: o status do pedido na tela de confirmação só muda por evento do WebSocket; se a conexão do cliente cair, o selo fica desatualizado até recarregar | Aberto, baixo | Só afeta o que o cliente vê; a cozinha e o aviso por WhatsApp não dependem disso. Correção sugerida: reler o status a cada reconexão |
| Keep-alive do Render pelo agendador do GitHub é pouco confiável | Aceito | Os frontends tratam o backend acordando; alternativa: plano sem hibernação |

## 6. Checklist do código

- [x] PRs #1 a #9 mescladas na `master`, com CI verde em `b7d9a1d`.
- [x] Online aceita somente PIX Copia e Cola, sem redirecionamento.
- [x] Balcão aceita dinheiro, PIX, crédito e débito e vai direto para a cozinha, sem marcar como pago.
- [x] Pedido online só chega à cozinha depois da confirmação financeira validada, uma única vez.
- [x] Horário de funcionamento testado aberto e fechado, sem bypass em produção.
- [x] Falha do WebSocket não perde pedido; pedido liberado enquanto o painel da cozinha conecta aparece na leitura de confirmação.
- [x] Sem gateway simulado em produção; sem provedor, o online é recusado.
- [x] `npm audit` de produção limpo nos frontends, nas Lambdas e no E2E.
- [x] Infraestrutura como código validada.
- [ ] Evidências de produção registradas (seção 9).
- [ ] Homologação com provedores reais.

## 7. Smoke tests pós-deploy (produção, sem escrita)

Rodar depois de cada deploy, fora do horário do restaurante quando possível. Nenhum destes passos cria pedido ou
cobrança.

```bash
curl -s https://pedacinho-de-maria.onrender.com/actuator/health
```

Esperado: `{"status":"UP"}` (no primeiro acesso, o backend pode levar até cerca de 1 minuto para acordar).

```bash
node scripts/homologacao/verificar.mjs --ambiente prod --relatorio prod-smoke.json
```

Esperado: nenhuma falha e `onlineAvailable=false`.

| # | Verificação | Como | Esperado |
|---|---|---|---|
| 1 | Health | comando acima | `UP` |
| 2 | Cardápio | abrir o Customer App no celular | Pratos com fotos, sem "Carregando cardápio" infinito |
| 3 | PIX desligado | etapa de pagamento do Customer App | Só "Pagar no balcão" disponível |
| 4 | Landing | abrir a Landing | Links para cliente, cozinha e admin funcionando |
| 5 | Cozinha | login com conta aprovada | Quadro carrega; sem aviso de conexão interrompida |
| 6 | Admin | login da proprietária | Lista de contas carrega |
| 7 | Console do navegador | F12 nas quatro aplicações | Sem 404, sem erro de CSP ou CORS |
| 8 | Pedido de balcão de teste | **só com aprovação operacional**, no horário do restaurante | Aparece na cozinha na hora como "Cobrar no balcão"; marcar como entregue depois |

## 8. Checklist da homologação real

Ordem obrigatória (detalhes, variáveis, validação e rollback de cada etapa em `FINALIZACAO-PROJETO.md`):

- [ ] Etapa 1: MongoDB Atlas com usuário novo `readWrite` e credencial antiga revogada **depois** de validar a nova.
- [ ] Etapa 2: OpenPix sandbox (AppID e chave pública do webhook).
- [ ] Etapa 3: AWS de homologação (`sam deploy`), alarmes recebidos por e-mail.
- [ ] Etapa 4: Render de homologação pelo Blueprint `infra/render/render.homologacao.yaml`.
- [ ] Etapa 5: Meta WhatsApp (número de teste, modelo aprovado, webhook).
- [ ] Etapa 6: E2E real em homologação, com os 10 cenários e o relatório `hml-*.json`.
- [ ] Etapa 7: revisão dos gates de produção.

## 9. Evidências para registrar

| Evidência | Responsável | Resultado |
|---|---|---|
| Commit publicado no backend de produção (Render, aba Events) | Proprietário | Confirmado verbalmente; registrar o hash |
| `/actuator/health` de produção | Proprietário | Pendente. Indício: keep-alive do GitHub Actions com 4/4 respostas em 15/12/2026 ([execução 49551326887](https://github.com/GuilhermeDoSantoss/pedacinhos-de-maria/actions/runs/49551326887)) |
| `prod-smoke.json` do `verificar.mjs` | Proprietário | Pendente |
| Captura do console do navegador sem erros nos quatro sites | Proprietário | Pendente |
| Pedido de balcão de teste na cozinha de produção | Proprietário, com aprovação operacional | Pendente |
| Cozinha recebendo pedidos em tempo real (ambiente local) | Automação | Feito: E2E local 77/77 e vídeo `docs/assets/readme/video/` |
| Relatório da homologação real (`hml-*.json`) | Proprietário e engenharia | Pendente (etapa 6) |

## 10. Critérios para liberar o PIX em produção

Todos precisam ser verdadeiros; a decisão final é do responsável, por escrito.

- [ ] Homologação real completa, com os 10 cenários aprovados e evidências registradas.
- [ ] Credencial antiga do Atlas revogada e usuário de produção com permissão mínima.
- [ ] Alarmes da AWS testados (DLQ, 5xx, HMAC recusado, evento parado) e chegando a quem responde.
- [ ] `APP_PAYMENT_RECOVERY_ENABLED=true` em produção, para cobrir webhook perdido.
- [ ] Runner `p4-ops` testado em homologação, com o procedimento de quarentena conhecido por quem opera.
- [ ] Nenhuma mensagem na DLQ de homologação sem explicação.
- [ ] Rollback do PIX ensaiado (seção 12).

## 11. Primeiro pagamento real

Resumo das etapas 10 e 11 de `FINALIZACAO-PROJETO.md`:

1. Fora do horário de pico, definir `PAYMENT_PROVIDER=openpix`, as credenciais de produção da OpenPix e
   `APP_PAYMENT_ONLINE_CREATION_ENABLED=true`. Fazer o deploy e conferir o health e `onlineAvailable=true`.
2. Uma pessoa da equipe faz **um** pedido online de valor baixo e paga com o próprio PIX.
3. Conferir: pedido aparece na cozinha como "Pago online · PIX", pagamento `PAID` no MongoDB, invocação das duas
   Lambdas, fila e DLQ vazias, cliente vê "pago".
4. Acompanhar o primeiro turno com o PIX aberto: alarmes, DLQ, 5xx e pagamentos presos em `PENDING`.

## 12. Plano de rollback

| Situação | Ação | Efeito |
|---|---|---|
| Deploy novo com erro (health fora de `UP` em 10 min, 5xx, login falhando) | Render → Rollback para o deploy anterior anotado | Imediato; os dados são compatíveis com a versão anterior |
| Problema no PIX em produção | `APP_PAYMENT_ONLINE_CREATION_ENABLED=false` (ou `PAYMENT_PROVIDER` vazio) e deploy | Online indisponível; balcão continua; pagamentos já criados continuam sendo confirmados |
| Código com defeito já na `master` | `git revert -m 1 <merge>` via PR | Remove a mudança sem reescrever histórico |
| Credencial nova do Atlas falhando | Voltar `MONGODB_URI` para a anterior (enquanto ela ainda não foi revogada) | Por isso a revogação é o último passo |

## 13. Registro de versão

| Versão | Data | Commit | Estado |
|---|---|---|---|
| `1.2.0-rc.1` | 14/12/2026 | `b7d9a1d` | Release candidate: código completo, CI verde, homologação externa pendente |
| `1.2.0` | — | — | Depois da homologação real e do primeiro pagamento real bem-sucedido (etapa 12) |

## 14. Como promover para a versão final

1. Opcional antes da homologação: marcar o candidato com `git tag v1.2.0-rc.1 b7d9a1d`. É uma marca de candidato,
   não de go-live.
2. Executar as etapas 1 a 11 de `docs/operations/FINALIZACAO-PROJETO.md`.
3. Só então: trocar a versão do `pom.xml` para `1.2.0` via PR e criar a tag `v1.2.0` (etapa 12).

Se a homologação encontrar defeito, a correção entra por PR e a versão passa a `1.2.0-rc.2`.
