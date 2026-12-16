# Notas de versão — Pedacinhos de Maria 1.2.0-rc.1

| Campo | Valor |
|---|---|
| Versão candidata | `1.2.0-rc.1` (`pom.xml`) |
| Versão final proposta | `1.2.0`, depois da homologação externa aprovada e da estabilidade em produção |
| Base | `master` em [`b7d9a1d`](https://github.com/GuilhermeDoSantoss/pedacinhos-de-maria/commit/b7d9a1d) (PR #9), mais a PR de documentação de vídeo e release |
| CI da base | [execução 49202290727](https://github.com/GuilhermeDoSantoss/pedacinhos-de-maria/actions/runs/49202290727): 5 jobs verdes, 2.410 testes, nenhuma falha |
| Estado | **Release candidate.** Código completo e testado; homologação com provedores reais pendente; PIX desligado em produção |
| Atualizado em | 16/12/2026 |

Este documento não autoriza go-live, ativação do PIX nem criação de tag definitiva. O parecer de go-live está em
[`PARECER-HOMOLOGACAO-GO-LIVE.md`](PARECER-HOMOLOGACAO-GO-LIVE.md); o roteiro manual, em [`FINALIZACAO-PROJETO.md`](FINALIZACAO-PROJETO.md);
a checagem da versão, em [`RELEASE-CANDIDATE.md`](RELEASE-CANDIDATE.md).

## 1. Resumo

O Pedacinhos de Maria é o sistema de pedidos de um restaurante familiar. O cliente pede pelo celular, sem login e
sem cadastro, e o pedido chega à cozinha em tempo real. A versão 1.2.0 fecha as duas formas de pagamento:

- **Balcão:** dinheiro, PIX presencial, cartão de crédito ou débito. O pedido vai direto para a cozinha e é pago na
  retirada. O sistema nunca o marca como pago.
- **Online:** somente PIX Copia e Cola, exibido no próprio app, sem redirecionamento. O pedido só chega à cozinha
  depois de uma confirmação de pagamento verificada no provedor, e uma única vez.

A confirmação online passa por OpenPix → API Gateway → Lambda (RSA-SHA256) → SQS/DLQ → Lambda (HMAC) → backend
(consulta ao provedor e confirmação idempotente). Essa cadeia está implementada e testada de ponta a ponta no
ambiente local, com OpenPix e Meta simuladas. **Ainda não foi homologada com as contas reais.**

## 2. Novidades por área

### Pedido do cliente
- Assistente de pedido no celular: prato, acompanhamento, extras e bebidas, com total estimado. O total oficial é
  recalculado no servidor a partir do catálogo.
- Dados mínimos: nome, horário de retirada (validado entre 11:00 e 15:30, horário de Brasília), tipo de pedido,
  telefone e consentimento explícito para o aviso por WhatsApp.
- Chave de idempotência no envio: um toque duplo não cria dois pedidos.
- Tela de PIX Copia e Cola com botão de copiar, prazo visível e consulta do status a cada 4 s.
- Tratamento do backend acordando (cold start do Render): aviso ao cliente e novas tentativas, sem recarregar a página.

### Cozinha
- Quadro em tempo real (WebSocket/STOMP com JWT), com reconexão automática, dupla leitura a cada conexão e
  ressincronização a cada 60 s.
- Fluxo AGUARDANDO → PREPARANDO → PRONTO → ENTREGUE; selo "Pago online · PIX" ou "Cobrar no balcão".
- Aviso de pedido pronto por WhatsApp, só com consentimento, sem duplicidade e com opção de recusa pela cozinha.

### Pagamentos
- Reserva do pagamento gravada **antes** da chamada ao provedor; falha ou timeout na criação vai para quarentena,
  sem segunda cobrança ([ADR 0008](../adr/0008-payment-reservation-before-provider-call.md)).
- Criação de cobrança fechada por padrão: sem provedor configurado, o online é recusado e o balcão continua
  ([ADR 0009](../adr/0009-online-payment-creation-fail-closed.md)).
- Confirmação idempotente por atualização condicional no MongoDB; eventos duplicados, fora de ordem ou expirados
  não liberam o pedido duas vezes nem desfazem uma confirmação.
- Recuperação: agendador que confirma pagamentos com webhook perdido e runner `p4-ops` para a quarentena.

### Segurança
- Assinatura RSA-SHA256 do webhook da OpenPix e HMAC-SHA256 com janela de ±60 s entre Lambda e backend
  ([ADR 0004](../adr/0004-two-separate-hmac-secrets.md)).
- Sessão STOMP encerrada junto com o JWT; rotas da cozinha e do Admin exigem token; contas novas nascem pendentes
  e só entram depois da aprovação do OWNER.
- CSP nos quatro frontends, cabeçalhos de segurança, CORS só para as origens configuradas, limite de tentativas de
  login e logs sem telefones, e-mails completos, BR Codes ou segredos.
- Gateway simulado e relógio simulado recusados no perfil de produção.

### Infraestrutura e qualidade
- Template SAM das Lambdas, da fila, da DLQ e de 4 alarmes do CloudWatch, validado com `cfn-lint` e `sam build`
  (ainda não implantado).
- Spring Boot 3.5.16 e Java 21.
- CI com suíte completa do backend em MongoDB descartável, testes dos frontends e das Lambdas, validação da
  infraestrutura e E2E local em navegador; novas tentativas quando o Maven Central responde 429.
- README em português com diagramas, capturas reais e vídeo de demonstração em duas versões (com e sem legendas de
  narração), SRT e roteiro.

## 3. Changelog técnico

| PR | Commit de merge | Data | Conteúdo |
|---|---|---|---|
| [#1](https://github.com/GuilhermeDoSantoss/pedacinhos-de-maria/pull/1) | `05c56f1` | 13/12/2026 | Integração principal: OpenPix e PIX Copia e Cola, Lambdas, SQS/DLQ, WhatsApp |
| [#2](https://github.com/GuilhermeDoSantoss/pedacinhos-de-maria/pull/2) | `aaf0608` | 13/12/2026 | Correções da auditoria de segurança da Fase 1: rate limit, logs, WebSocket, CSP, dependências, alarmes SAM |
| [#3](https://github.com/GuilhermeDoSantoss/pedacinhos-de-maria/pull/3) | `9de4f50` | 13/12/2026 | E2E local com vários componentes, correções e preparação do go-live; índices TTL sem `collMod` |
| [#4](https://github.com/GuilhermeDoSantoss/pedacinhos-de-maria/pull/4) | `1913f48` | 13/12/2026 | Hotfix P1: Customer App não carregava (import quebrado), timeouts, cold start e keep-alive |
| [#5](https://github.com/GuilhermeDoSantoss/pedacinhos-de-maria/pull/5) | `8be4e91` | 13/12/2026 | Favicon (rosa) nos quatro frontends |
| [#6](https://github.com/GuilhermeDoSantoss/pedacinhos-de-maria/pull/6) | `cb75a49` | 14/12/2026 | Release candidate: regras de pagamento comprovadas, correções da cozinha e acessibilidade |
| [#7](https://github.com/GuilhermeDoSantoss/pedacinhos-de-maria/pull/7) | `55c91ca` | 14/12/2026 | Spring Boot 3.3.13 → 3.5.16 |
| [#8](https://github.com/GuilhermeDoSantoss/pedacinhos-de-maria/pull/8) | `9ffccaa` | 14/12/2026 | README em português com diagramas, capturas reais e vídeo de demonstração |
| [#9](https://github.com/GuilhermeDoSantoss/pedacinhos-de-maria/pull/9) | `b7d9a1d` | 14/12/2026 | CI: novas tentativas quando o Maven Central responde 429 |
| PR desta documentação | — | 16/12/2026 | Vídeo com legendas, SRT, roteiro, estas notas e o parecer de homologação e go-live |

Nenhuma mudança de esquema exige migração manual. Os índices TTL são criados sem `collMod`, o que permite usar no
Atlas um usuário só com `readWrite` (etapa 1 da finalização).

## 4. Evidências de teste

| Evidência | Resultado | Fonte |
|---|---|---|
| CI da `master` em `b7d9a1d` | 5 jobs verdes (`suite-completa`, `reservation-it`, `frontends-e-lambdas`, `infra`, `e2e-local`) | [execução 49202290727](https://github.com/GuilhermeDoSantoss/pedacinhos-de-maria/actions/runs/49202290727) |
| Backend Java | 1.615 aprovados | mesma execução |
| `PaymentReservationMongoIT` | 14 aprovados | mesma execução |
| Frontends (Customer 187, Kitchen 250, Admin 59, Landing 27, imports 4, favicon 12) | 539 aprovados | mesma execução |
| Lambdas (Webhook 84, Consumer 81) | 165 aprovados | mesma execução |
| E2E local (jar real, MongoDB, ElasticMQ, as duas Lambdas, WebSocket, Chromium) | 77 aprovados | mesma execução |
| **Total** | **2.410 aprovados, 0 falhas, 0 ignorados** | |
| Backend de produção respondendo | `KEEP_ALIVE_SUCCESS` 4 de 4 em 15/12/2026, 18:30–18:42 UTC (`/internal/keep-alive`) | [execução 49551326887](https://github.com/GuilhermeDoSantoss/pedacinhos-de-maria/actions/runs/49551326887) |

O E2E local usa a OpenPix e a Meta **simuladas**. Ele prova o código e o encadeamento dos componentes, não as contas
reais. O relatório de homologação real (`hml-*.json`, gerado por `scripts/homologacao/verificar.mjs`) ainda não
existe porque os serviços externos não estão configurados.

## 5. Estado da produção

| Item | Estado | Como foi verificado |
|---|---|---|
| Quatro sites e backend no Render | No ar, pedidos de balcão | Confirmação do proprietário; keep-alive do GitHub Actions em 15/12/2026 |
| Commit publicado no backend | Informado pelo proprietário como o mais recente | Registrar o hash da aba Events do Render (pendente) |
| PIX online | **Desligado** (`PAYMENT_PROVIDER` vazio) | Configuração esperada em `RELEASE-CANDIDATE.md` §4 |
| Credencial antiga do Atlas | **Ainda não rotacionada** | Pendente do dono da conta |
| AWS (Lambdas, SQS, alarmes) | Não implantada | — |
| Meta WhatsApp | Não configurada | — |

A automação deste repositório não acessa os endereços do Render a partir do ambiente de desenvolvimento. Por isso,
o health detalhado e o smoke de produção continuam como evidências a registrar pelo proprietário
(`RELEASE-CANDIDATE.md` §9).

## 6. Riscos conhecidos

Os riscos remanescentes e o tratamento de cada um estão em [`RELEASE-CANDIDATE.md` §5](RELEASE-CANDIDATE.md#5-riscos-remanescentes).
Os principais para o go-live:

1. Credencial antiga do MongoDB Atlas no histórico do Git, ainda válida até a rotação.
2. Cadeia de pagamento nunca exercitada com OpenPix, AWS e Meta reais.
3. Alarmes da AWS não testados com destinatário real.
4. Cold start do Render (87–95 s medidos), que exige a fila dimensionada ([ADR 0006](../adr/0006-sqs-timeout-sizing-render-coldstart.md)) e paciência do cliente no primeiro acesso.

## 7. Decisões de arquitetura

| ADR | Decisão |
|---|---|
| [0001](../adr/0001-sqs-standard-no-exactly-once.md) | Fila SQS padrão; o efeito único é garantido no backend |
| [0002](../adr/0002-webhook-lambda-no-replay-storage.md) | Lambda de webhook sem armazenamento de replay |
| [0003](../adr/0003-financial-rule-stays-in-spring.md) | A regra financeira fica no Spring, não nas Lambdas |
| [0004](../adr/0004-two-separate-hmac-secrets.md) | Segredos separados para cada salto |
| [0005](../adr/0005-409-is-retryable.md) | `409` deve ser tentado de novo |
| [0006](../adr/0006-sqs-timeout-sizing-render-coldstart.md) | Timeout da fila dimensionado para o cold start do Render |
| [0007](../adr/0007-400-404-are-not-discarded.md) | `400` e `404` não são descartados |
| [0008](../adr/0008-payment-reservation-before-provider-call.md) | Reserva antes da chamada ao provedor |
| [0009](../adr/0009-online-payment-creation-fail-closed.md) | Criação de cobrança online fechada por padrão |
| [0010](../adr/0010-openpix-pix-copia-e-cola.md) | OpenPix com PIX Copia e Cola |

Contratos entre componentes: [`docs/adr/contracts.md`](../adr/contracts.md).

## 8. Condições para a tag definitiva `v1.2.0`

A tag `v1.2.0` só pode ser criada quando **todas** forem verdadeiras e o responsável aprovar por escrito:

- [ ] Etapas 1 a 7 de `FINALIZACAO-PROJETO.md` concluídas, com o relatório `hml-*.json` anexado.
- [ ] Os 18 cenários de [`PARECER-HOMOLOGACAO-GO-LIVE.md`](PARECER-HOMOLOGACAO-GO-LIVE.md) com evidência real.
- [ ] Credencial antiga do Atlas revogada, depois de validar a nova.
- [ ] Smoke de produção (`verificar.mjs --ambiente prod`) aprovado depois do último deploy.
- [ ] PIX ativado com autorização explícita, primeiro pagamento real conferido e um turno completo sem incidente.
- [ ] `pom.xml` passado para `1.2.0` por PR, com CI verde.

Antes disso, a única marca aceitável é a de candidato, opcional: `git tag v1.2.0-rc.1 b7d9a1d`. Ela não foi criada
por esta automação. Se a homologação encontrar defeito, a correção entra por PR e a versão passa a `1.2.0-rc.2`.
