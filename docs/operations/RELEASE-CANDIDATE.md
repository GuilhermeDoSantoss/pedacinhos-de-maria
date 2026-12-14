# Release candidate 1.2.0-rc.1

Versão candidata do Pedacinhos de Maria: o código que vai para a homologação com os provedores reais e, depois dela,
vira a versão `1.2.0`. Este documento diz o que a versão contém, o que está comprovado, o que ainda não está e como
promovê-la.

**Não é a versão de go-live.** Nenhuma tag definitiva deve ser criada antes da homologação real
(`docs/operations/FINALIZACAO-PROJETO.md`, etapas 1 a 7).

## 1. Conteúdo

| Origem | O que trouxe |
|---|---|
| PR #1 | Integração principal: pagamentos (OpenPix, PIX Copia e Cola), Lambdas, SQS/DLQ, WhatsApp |
| PR #2 | Correções de segurança da Fase 1 (sessão STOMP expira com o JWT, CSP nos frontends, auditoria de segredos e logs) |
| PR #3 | Suíte E2E local, validação de infraestrutura, scripts de homologação, roteiro de go-live, índices TTL sem `collMod` desnecessário (pré-requisito do usuário `readWrite` no Atlas) |
| PR #4 | Hotfix do carregamento infinito do Customer App |
| PR #5 | Favicon (rosa) nos quatro frontends |
| PR #6 | Regras de negócio de pagamento comprovadas por teste, acessibilidade, robustez do WebSocket, este release candidate |

Versão no `pom.xml`: `1.2.0-rc.1`.

## 2. O que está comprovado

Fonte de verdade: a execução do GitHub Actions no último commit da PR #6 (workflow "Backend tests", cinco jobs). Os
números abaixo são os dessa execução.

| Camada | Testes | O que é real | O que é simulado |
|---|---|---|---|
| Backend Java (unitários e integração) | 1.615 | Spring, MongoDB 7 descartável, HTTP, STOMP | Provedores externos |
| Smoke HTTP no perfil `prod` | 1 job | Jar real contra MongoDB descartável | Provedores externos |
| Customer App | 187 | Módulos JavaScript reais | DOM e rede |
| Kitchen Dashboard | 250 | Módulos JavaScript reais | DOM e rede |
| Admin | 59 | Módulos JavaScript reais | DOM e rede |
| Landing | 27 | Módulos JavaScript reais | DOM |
| Imports e favicon | 4 + 12 | Arquivos publicados | Nada |
| Lambda de webhook | 84 | Código da Lambda, RSA-SHA256 | AWS |
| Lambda consumer | 81 | Código da Lambda, HMAC | AWS e backend |
| Infraestrutura | `cfn-lint`, `sam validate`, smoke dos handlers | Template SAM | Conta AWS |
| E2E local | 77 | Jar do backend, MongoDB, SQS (ElasticMQ), as duas Lambdas, WebSocket, Chromium | **OpenPix e Meta** |

Regras de negócio de pagamento e os testes de cada uma: `docs/business-rules/REGRAS-DE-PAGAMENTO.md`.

## 3. O que não está comprovado

O E2E local usa a OpenPix e a Meta simuladas. Ainda dependem de homologação com contas reais:

- cobrança PIX criada e paga no sandbox da OpenPix, com o webhook real chegando pelo API Gateway;
- as Lambdas, a fila e a DLQ numa conta AWS (`sam deploy` de homologação);
- o backend e os frontends num ambiente de homologação do Render;
- o aviso de pedido pronto chegando a um celular pela API da Meta;
- o comportamento em produção desta versão (esta sessão de desenvolvimento não tem acesso de rede à produção).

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
| Spring Boot 3.3 fora do suporte gratuito desde 06/2025 | Aberto, correção pronta | Atualização para 3.5.16 isolada na PR #7 (sem mudança de código). O 3.5 também saiu do suporte gratuito em 06/2026: a migração para 4.x fica planejada para depois do go-live |
| HMAC v2 entre Lambda e backend | Não executado, de propósito | Exige deploy coordenado: `docs/security/hmac-v2-migration-plan.md` |
| JWT da cozinha não é revogável antes de expirar (1 h) | Aceito | Expiração curta; sessão STOMP encerra junto com o token |
| Pagamento em quarentena exige ação manual (`p4-ops`) | Aceito | Seguro (nunca cobra duas vezes); roteiro em `FINALIZACAO-PROJETO.md` |
| Avisos de dependência só de teste (Jest 29, 19 moderados por Lambda) | Aceito | Não vão para produção (`npm audit --omit=dev` = 0); o Jest 30 não elimina os avisos |
| Acessibilidade: 5 avisos moderados de ordem de títulos (h1 seguido de h3) no cardápio e no admin | Aberto, baixo | Não é falha da WCAG nem bloqueia teclado ou leitor de tela; trocar o nível do título exige conferir o visual |
| Customer App: o status do pedido na tela de confirmação só muda por evento do WebSocket; se a conexão do cliente cair, o selo fica desatualizado até recarregar | Aberto, baixo | Só afeta o que o cliente vê; a cozinha e o aviso por WhatsApp não dependem disso. Correção sugerida: reler o status a cada reconexão |
| Keep-alive do Render pelo agendador do GitHub é pouco confiável | Aceito | Os frontends tratam o backend acordando; alternativa: plano sem hibernação |

## 6. Checklist do código

- [x] Todas as PRs anteriores (#1 a #5) estão na `master`.
- [x] Online aceita somente PIX Copia e Cola, sem redirecionamento.
- [x] Balcão aceita dinheiro, PIX, crédito e débito e vai direto para a cozinha, sem marcar como pago.
- [x] Pedido online só chega à cozinha depois da confirmação financeira validada, uma única vez.
- [x] Horário de funcionamento testado aberto e fechado, sem bypass em produção.
- [x] Falha do WebSocket não perde pedido; pedido liberado enquanto o painel da cozinha conecta aparece na leitura de confirmação.
- [x] Sem gateway simulado em produção; sem provedor, o online é recusado.
- [x] `npm audit` de produção limpo nos frontends, nas Lambdas e no E2E.
- [x] Infraestrutura como código validada.
- [ ] CI verde no último commit da PR #6 (conferir antes do merge).
- [ ] Merge da PR #6 aprovado pelo responsável.
- [ ] Homologação com provedores reais.

## 7. Como promover para a versão final

1. Aprovar e mesclar a PR #6 na `master` (o CI roda de novo na `master`).
2. Opcional antes da homologação: marcar o candidato com `git tag v1.2.0-rc.1 <commit da master>`. É uma marca de
   candidato, não de go-live.
3. Executar as etapas 1 a 11 de `docs/operations/FINALIZACAO-PROJETO.md`.
4. Só então: trocar a versão do `pom.xml` para `1.2.0` via PR e criar a tag `v1.2.0` (etapa 12).

Se a homologação encontrar defeito, a correção entra por PR e a versão passa a `1.2.0-rc.2`.
