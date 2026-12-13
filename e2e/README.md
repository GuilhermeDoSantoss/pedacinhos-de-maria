# E2E local — Pedacinho de Maria

Suíte de ponta a ponta que sobe **componentes reais** na própria máquina (ou no CI) e valida a conversa entre eles.
Nenhuma chamada sai da máquina: **OpenPix e Meta são simuladas** e não há cobrança nem mensagem real.

## Classificação dos testes do projeto

| Tipo | Onde | Provedores | O que prova |
|---|---|---|---|
| Unitário com mock | `src/test/java` (maioria), `*/test`, `pedacinho-frontend/tests` | mocks | regras isoladas |
| Integração com componente real | `*MongoIntegrationTest`, `PaymentReservationMongoIT`, `*TransportTest` | MongoDB/Tomcat reais | persistência, concorrência, HTTP real |
| Contrato com provedor simulado | `OpenPixPaymentGatewayHttpTest`, `WhatsAppCloudApi*`, fakes de `e2e/lib` | servidor HTTP simulado | formato das requisições e respostas |
| **E2E local sem provedores externos** | **esta pasta** | **OpenPix e Meta simuladas** | **fluxo completo entre backend, MongoDB, SQS, Lambdas, WebSocket e navegador** |
| E2E real de homologação | `scripts/homologacao/` (manual, com credenciais) | **reais** (sandbox) | ambiente configurado de verdade |

Esta suíte **não é homologação real**. Ela não substitui o teste com a OpenPix sandbox, a AWS e a Meta.

## O que sobe

| Componente | Real ou simulado | Observação |
|---|---|---|
| Backend Spring Boot (`target/*.jar`) | real | perfil `e2e`, provedor `openpix`, WhatsApp ligado |
| MongoDB 7 | real (Docker) | banco `pt_test_e2e`, recriado a cada execução |
| SQS + DLQ | real (ElasticMQ, Docker) | mesma topologia do SAM; visibilidade de 2 s e 3 recebimentos até a DLQ, para o teste ser rápido |
| Lambda de webhook | real (`webhook-lambda/dist`) | chamada como API Gateway HTTP API (evento v2) |
| Lambda consumer | real (`consumer-lambda/dist`) | acionada como o event source da SQS (lote 1, apaga só em sucesso) |
| OpenPix | **simulada** (`lib/fakeOpenPix.mjs`) | contrato do gateway; webhooks assinados com RSA-SHA256 (chave gerada na execução) |
| Meta WhatsApp | **simulada** (`lib/fakeMeta.mjs`) | contrato do sender; nenhuma mensagem real |
| Frontends | reais (servidor estático) | Chromium headless (Playwright) |

O horário de retirada só aceita 11:00–15:30 (São Paulo). Fora disso, o backend do E2E recebe
`APP_ORDER_PICKUP_POLICY_START_AT` (relógio só da política de retirada; a aplicação recusa essa variável no perfil
`prod` e no Render) e o navegador usa um fuso em que são 12h.

## Cobertura (77 testes)

- **Pedido:** cardápio e imagens, total calculado, pedido online pendente invisível para a cozinha, PIX Copia e Cola
  sem redirecionamento, confirmação via webhook → Lambdas → SQS → backend, ticket único na cozinha por WebSocket,
  PREPARING → READY, transição inválida recusada, balcão (dinheiro, crédito, débito, PIX presencial), Idempotency-Key.
- **Regras de negócio de pagamento** (`tests/businessRules.mjs`):
  - balcão em dinheiro, PIX presencial, crédito e débito: gravado, `RECEIVED`, entregue à cozinha na hora pelo
    WebSocket, sem cobrança, sem webhook, sem registro de pagamento e nunca marcado como pago;
  - online com dinheiro, crédito ou débito recusado sem gravar; online com PIX fica `PENDING_PAYMENT`, fora da
    cozinha, com Copia e Cola e sem URL;
  - horário aberto simulado (limites 15:30 e 15:31), backend sem provedor (balcão segue, online recusado) e
    restaurante fechado simulado às 20:00 (nada aceito, nada na cozinha);
  - o relógio simulado é recusado com perfil `prod` e com `RENDER` (a aplicação não sobe).
- **WhatsApp:** aviso READY com template e telefone, sem duplicidade; falha do provedor e reenvio com confirmação;
  opt-out bloqueia o aviso.
- **Financeiro:** duplicidade (4 entregas, 1 liberação), fora de ordem, expiração, webhook sem assinatura, forjado ou
  adulterado (401, nada na fila), evento não verificado (409 → DLQ → redrive seguro após o pagamento), HMAC errado
  (alerta de segurança, DLQ, redrive), backend inalcançável (reentrega da SQS), falha 500 e timeout na criação
  (quarentena, sem segunda chamada ao provedor), timeout na consulta, rota interna sem HMAC, com HMAC de outro segredo
  ou com timestamp velho (replay), HMAC válido sem confirmação do provedor (fail-closed).
- **Recuperação** (backend reiniciado com `APP_PAYMENT_RECOVERY_ENABLED=true`): webhook perdido reconciliado uma vez,
  runner `p4-ops` (inspect só lê; escrita exige `--p4.confirm=ESCREVER`; adoção de cobrança não paga a encerra sem
  entregar ao cliente; adoção de cobrança paga libera a cozinha uma vez), integridade após reinício.
- **Segurança:** rotas protegidas, JWT vencido ou adulterado, KITCHEN pendente/aprovado sem acesso ao admin, STOMP
  anônimo e com token vencido, consulta pública sem telefone e sem sobrenome, validação de payload sem eco, limite de
  corpo (413), limite de login (429), cabeçalhos de segurança, CORS, actuator.
- **Navegador:** pedido de balcão feito só com o teclado (foco visível em cada controle) com axe-core nas etapas internas e no quadro da cozinha; pedido de balcão em débito pela tela, com o ticket "Cobrar no balcão" na cozinha e "Pago online" no pedido online; cardápio com o backend acordando (503 duas vezes, aviso e carga sem recarregar); pedido completo no celular com duplo toque (1 pedido), cozinha no desktop do ticket ao aviso de
  WhatsApp, queda do WebSocket com aviso e reconexão, JWT vencido volta ao login, erro HTTP com mensagem e botão
  reabilitado, 4 apps × 3 tamanhos (sem rolagem horizontal, sem violação de CSP, sem asset quebrado), axe-core sem
  violações críticas/sérias.
- **Auditoria de logs:** nenhum segredo, telefone, BR Code ou nome completo; e-mail da equipe só nos eventos de
  auditoria de quem agiu.

## Como rodar

Pré-requisitos: Java 21, Maven, Node 22, Docker (ou MongoDB e ElasticMQ já rodando) e Chromium do Playwright.

```bash
mvn -B -ntp -DskipTests package
(cd webhook-lambda && npm ci && npm run build)
(cd consumer-lambda && npm ci && npm run build)
cd e2e && npm ci && npx playwright install chromium && npm test
```

Com MongoDB e ElasticMQ externos (como no CI), defina `E2E_MONGO_URI` e `E2E_SQS_ENDPOINT`. Logs do backend e capturas
de tela de falhas ficam em `target/e2e/` (`E2E_ARTIFACTS_DIR` muda o destino). Portas usadas: 8080 (backend), 5500
(frontends), 18101–18103 (simuladores e webhook), 27017 e 9324 (Docker).
