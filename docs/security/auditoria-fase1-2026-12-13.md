# Auditoria de segurança — Fase 1 (13/12/2026)

Base: `integration/c2-clean` @ `344216a` (head da PR #1). Revisão de código do backend, das Lambdas, do template SAM,
dos arquivos de deploy, dos workflows e dos frontends. Nenhum segredo é reproduzido aqui.

## Corrigido nesta rodada

| # | Severidade | Problema confirmado | Correção | Teste |
|---|---|---|---|---|
| 1 | Média | Varredura com mais e-mails distintos que `max-tracked-emails` (2000) esgotava o balde de overflow do limitador por e-mail; a conta conhecida cuja janela expirava caía nele e recebia 429 enquanto durasse o ataque. | Vagas reservadas no limitador por e-mail para contas com login recente; a contagem por conta não muda. | `LoginRateLimitFilterTest.varreduraMaiorQueOMapaPorEmailNaoBloqueiaContaConhecida` (falhava antes), 4 testes novos em `FixedWindowRateLimiterTest` |
| 2 | Baixa | Corpo malformado: o log registrava a mensagem do Jackson, que ecoa o valor enviado pelo cliente (visto no log do CI). | Log com tipo do erro e caminho do campo. | `GlobalExceptionHandlerLogSafetyTest` (falhava antes) |
| 3 | Baixa | E-mail completo no log do cadastro (rota pública), aprovação, recusa e seeder do OWNER. | Máscara `p***@***.tld` (`LogMasking`). | `RegisterUserUseCaseTest.oLogDoCadastroNaoRegistraOEmailCompleto` (falhava antes) |
| 4 | Baixa | Grupos de log das Lambdas sem vínculo com a função (risco de grupo sem retenção e falha do stack). | `LoggingConfig` nas duas funções. | `cfn-lint` |
| 5 | Baixa | Divergência do segredo HMAC entre Render e Lambda só aparecia na DLQ. | Alarme sobre `CONSUMER_SECURITY_ALERT` e alarme de idade da fila principal (> 10 min). | `cfn-lint` |
| 6 | Info | `docker-compose.yaml` não subia o backend (faltavam `JWT_SECRET` e `PAYMENT_EVENTS_HMAC_SECRET`). | Variáveis obrigatórias com mensagem de erro. | `docker compose config` |
| 7 | Info | `render.yaml` mandava usar Root Directory `pedacinho-backend`, que não existe. | Instrução corrigida. | — |
| 8 | Info | Workflows de keep-alive sem bloco `permissions`. | `permissions: {}`. | — |
| 9 | Info | `backend.log` versionado com caminho local da máquina de desenvolvimento. | Removido do índice (já ignorado por `*.log`). | — |
| 10 | Baixa | Sessão STOMP da cozinha continuava recebendo `/topic/kitchen-orders` (com telefone do cliente) depois de o JWT vencer. | Expiração registrada por sessão: a entrega vira ERROR (o Spring fecha a sessão) e novos frames são recusados. O Kitchen Dashboard já volta ao login nesse caso. | `StompSessionExpiryTest` (5) |
| 11 | Baixa | Nenhum frontend tinha CSP; o JWT do admin e da cozinha fica em `localStorage`. | CSP estrita via `<meta>` nos 4 frontends (`script-src 'self'`, hashes para os handlers e estilos inline, `connect-src` só para o backend). | `csp.test.mjs` nas 4 suítes; Chromium headless sem violações e com bloqueio comprovado de script injetado e exfiltração |
| 12 | Baixa | Spring Boot 3.3.4 com correções de segurança pendentes (Tomcat, Spring Security, Spring Boot). | 3.3.13 (Framework 6.1.21, Security 6.3.10, Tomcat 10.1.42). | Suíte completa: 1.591 testes |
| 13 | Baixa (dev) | `npm audit`: `cross-spawn` crítico e `ws` alto em ferramentas de teste. | `npm audit fix` sem `--force`. Produção já tinha 0 alertas. | Suítes das Lambdas e do Customer App |

## Riscos aceitos ou adiados (com justificativa)

| # | Severidade | Item | Motivo de não corrigir agora |
|---|---|---|---|
| A1 | **Crítica (operacional)** | Credencial do Atlas no histórico de um repositório **público** | Exige acesso à conta Atlas. Runbook: `mongodb-atlas-credential-rotation.md`. |
| A2 | Baixa | HMAC Consumer→Spring assina só `"{ts}.{corpo}"`, sem método/caminho: uma requisição capturada pode ser reenviada em 60 s para outro `paymentId`. | Exige captura dentro do TLS; o Spring reconsulta a OpenPix e confere `correlationID` antes de mudar estado. Exige deploy coordenado: plano em 3 etapas, com testes e rollback, em `hmac-v2-migration-plan.md`. |
| A3 | Baixa | Segredo HMAC sem tamanho mínimo no Java. | O SAM exige `MinLength: 32` e o valor do Render tem de ser o mesmo. Validar no Java exigiria trocar fixtures de ~10 testes sem ganho prático. |
| A4 | Baixa | JWT não é revogável antes de 1 h (o filtro não consulta o status do usuário no banco). A parte do WebSocket foi corrigida (item 10). | Revogação exige consulta ao banco por requisição ou lista de bloqueio; em emergência, trocar o `JWT_SECRET` encerra todas as sessões. |
| A5 | Baixa | Segredo HMAC em variável de ambiente da Lambda (visível a quem tem `lambda:GetFunctionConfiguration`). | Mover para SSM SecureString após o go-live. |
| A6 | Baixa | JWT em `localStorage`. A CSP foi adicionada (item 11). A meta CSP não suporta `frame-ancestors` (proteção contra clickjacking). | Configurar os cabeçalhos `Content-Security-Policy` (com `frame-ancestors 'none'`) e `X-Frame-Options: DENY` nos Static Sites do Render, pelo painel (fora do repositório). |
| A7 | Baixa | Throttling global da HTTP API (5 rps) pode atrasar entregas reais da OpenPix sob tráfego abusivo. | A OpenPix reenvia e o Spring reconcilia por consulta. WAF por IP é opcional. |
| A8 | Baixa | A linha 3.3 do Spring Boot está fora do suporte OSS (já no último patch, 3.3.13); jest 29 com 19 alertas moderados (só teste); imagens Docker e actions por tag, não por digest. | Migrar para uma linha suportada (3.5 ou 4.x) e para jest 30 após o go-live, com a suíte completa como rede. |

## Verificado sem defeito

- Webhook Lambda: RSA-SHA256 sobre o corpo bruto (inclusive `isBase64Encoded`), 401 sem assinatura, limites de tamanho,
  logs sem corpo, BR Code ou dados do pagador.
- Consumer Lambda: `redirect: "error"`, timeout de 8 s < Lambda 10 s < visibilidade 60 s, sem segredo em log.
- Spring: comparação em tempo constante, janela de ±60 s, limite de corpo, rota interna só POST, `denyAll` no final,
  actuator só `health`, Swagger desligado em `prod`, CORS sem credenciais e sem curinga.
- Idempotência financeira: deduplicação por `providerEventId`, `findAndReplace` condicionado a status e revisão,
  índice único parcial de pagamento ativo por pedido, valor e moeda conferidos na OpenPix.
- Rate limiting não confia em `X-Forwarded-For`.
- Endpoints públicos de pedido devolvem só o primeiro nome; código do pedido com ~39,6 bits de entropia.
- IAM do SAM sem curingas; SQS com criptografia; DLQ com `maxReceiveCount: 5`.
- Workflows: sem `pull_request_target`, sem injeção via `${{ }}`, sem segredos.
- Histórico Git: varredura com gitleaks (178 commits) sem segredos além da URI do Atlas (falsos positivos em fixtures).
