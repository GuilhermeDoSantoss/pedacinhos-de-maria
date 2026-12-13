# Runbook — rotação da credencial do MongoDB Atlas

Situação levantada em 13/12/2026. Nenhum segredo é reproduzido neste documento.

## 1. Diagnóstico

| Verificação | Resultado |
|---|---|
| Visibilidade do repositório | **Público**. Qualquer pessoa pode clonar o histórico completo. |
| Arquivos atuais (`master` e `integration/c2-clean`) | Sem credencial real. As únicas URIs com usuário e senha são fixtures de teste apontando para `127.0.0.1` ou `*.invalid`. |
| Histórico Git | URI `mongodb+srv://` do cluster de produção com usuário e senha em `application*.yml`, adicionada nos commits `48ed2a9`, `576dca1` e `55ee17a` e removida em `99bc06a`, `7852878` e `cb2bedf`. |
| Senhas distintas expostas | **2** senhas diferentes do **mesmo** usuário de banco (comparação por hash, sem leitura do valor). |
| Workflows do GitHub Actions | Nenhum usa `MONGODB_URI` ou segredo do Atlas. O CI usa MongoDB descartável em `127.0.0.1` e falha se a variável vier do ambiente. |
| Varredura gitleaks (histórico completo, 178 commits) | 6 alertas, todos falsos positivos em fixtures de teste (`example.com`, UUID de `Idempotency-Key`). |

Conclusão: a credencial deve ser considerada **comprometida**. Remover o arquivo não basta, porque o histórico é
público e pode já ter sido copiado. Reescrever o histórico (`git filter-repo`) não substitui a rotação: forks, caches e
clones antigos continuam com o valor. A ação obrigatória é **rotacionar e revogar**.

## 2. Quem depende da credencial

| Consumidor | Onde o valor vive | Ação na rotação |
|---|---|---|
| Backend no Render (`pedacinho-backend`) | Variável `MONGODB_URI` no painel do Render | Trocar o valor e reimplantar |
| Desenvolvimento local | `.env` ou shell de quem desenvolve (`docker-compose.yaml` lê `${MONGODB_URI}`) | Cada pessoa atualiza o próprio `.env` |
| CI (GitHub Actions) | Não depende | Nenhuma |
| Lambdas (AWS) | Não dependem (falam com o backend por HTTPS + HMAC) | Nenhuma |

## 3. Ações que exigem acesso à conta MongoDB Atlas (proprietária)

1. **Database Access → Add New Database User**: criar um usuário **novo** (nome diferente do antigo), senha gerada
   pelo Atlas com 24+ caracteres, papel `readWrite` **somente** no banco da aplicação (não `atlasAdmin`, não
   `readWriteAnyDatabase`).
2. **Network Access**: revisar a lista de IPs. Se houver `0.0.0.0/0`, registrar como risco (o Render free não tem IP
   fixo); se o plano permitir, restringir aos IPs de saída do Render.
3. **Project → Activity Feed / Database Access History**: verificar acessos com o usuário antigo desde 25/07/2026 (data
   do primeiro commit com a URI). Acesso de origem desconhecida = incidente: preservar os logs antes de revogar.
4. Depois da validação (seção 4): **apagar** o usuário antigo (não apenas trocar a senha).

## 4. Procedimento (janela recomendada: fora do horário do restaurante)

| Passo | Ação | Validação | Rollback |
|---|---|---|---|
| 0 | Anotar o deploy atual do Render (ID do deploy ativo). | — | — |
| 1 | Criar o usuário novo no Atlas (seção 3, item 1). O usuário antigo continua ativo. | Usuário aparece em Database Access. | Apagar o usuário novo. |
| 2 | Testar a URI nova fora da produção: `mongosh "<URI nova>" --eval 'db.runCommand({ping:1})'` numa máquina autorizada. | Resposta `{ ok: 1 }`. | Corrigir permissões do usuário novo. |
| 3 | Render → `pedacinho-backend` → Environment: trocar `MONGODB_URI` pela URI nova e salvar (gera deploy). | Logs: `STARTUP_MONGO_INDEXES`; `GET /actuator/health` = `UP`; `GET /api/v1/menu` = 200; login da cozinha funciona. | Restaurar a URI antiga no painel (usuário antigo ainda existe) ou "Rollback" para o deploy do passo 0. |
| 4 | Observar 30 minutos: pedidos de teste no balcão, painel da cozinha recebendo via WebSocket. | Sem `MongoSecurityException` / `Authentication failed` nos logs. | Igual ao passo 3. |
| 5 | Apagar o usuário antigo no Atlas. | — | Não há rollback: só executar após o passo 4 estável. |
| 6 | Verificar a revogação: `mongosh "<URI antiga>" --eval 'db.runCommand({ping:1})'`. | Deve falhar com `Authentication failed`. | — |
| 7 | Avisar quem desenvolve para atualizar o `.env` local. | — | — |

## 5. Prevenção

- `.gitignore` já ignora `.env`, `.env.*`, `*.pem`, `*.key`, `*.p12` e `*.log`.
- `application*.yml` não têm valor padrão para `MONGODB_URI`, `JWT_SECRET` e `PAYMENT_EVENTS_HMAC_SECRET`.
- Recomendado: habilitar **Secret scanning** e **Push protection** em Settings → Code security do GitHub (gratuito
  em repositório público). Requer permissão de administração do repositório.
- Opcional, após a rotação: reescrever o histórico para remover a URI antiga. Só tem valor cosmético depois da
  revogação e exige force-push na `master` e reclonagem por todos; não recomendado agora.
