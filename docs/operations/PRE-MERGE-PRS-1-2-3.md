# Verificação pré-merge das PRs #3, #2 e #1 (13/12/2026)

Parecer técnico para integrar as três PRs e deixar a `master` verde, **antes** da configuração do MongoDB Atlas.
Nenhum merge, deploy ou alteração de produção foi feito.

## 1. Estado verificado

| PR | Base ← head | Head | Commits | Conflito | CI no head |
|---|---|---|---|---|---|
| #3 | `claude/gracious-davinci-8no63c` ← `claude/fase6-7-preparacao` | ver a PR | 13+ | não (0 atrás da base) | 6/6 verdes |
| #2 | `integration/c2-clean` ← `claude/gracious-davinci-8no63c` | `934b029` | 10 | não (0 atrás) | 4/4 verdes |
| #1 | `master` ← `integration/c2-clean` | `344216a` | 32 (135 no total) | não (0 atrás) | 3/3 verdes |

A cadeia é linear: `master (9f17f05)` → `integration/c2-clean` → PR #2 → PR #3. Nenhum merge descarta commits da base;
a única remoção de arquivo na cadeia é o `backend.log`, que era versionado por engano.

A `master` está vermelha (`9f17f05`) porque `PAYMENT_PROVIDER` tinha padrão `fake` e o guard de segurança recusa
simulação. Isso já está corrigido na `integration/c2-clean`. Nada mais impede a `master` de ficar verde.

## 2. Deploy automático

- **GitHub Actions: nenhum workflow faz deploy.**
  - `backend-tests.yml` e `p4-mongo-it.yml` só testam, com `permissions: contents: read` e sem segredos.
  - Os workflows de keep-alive só fazem `GET /internal/keep-alive`, rota que continua existindo.
- **O deploy vem do Render**, pela integração com o GitHub: um push na branch configurada dispara um novo deploy
  quando o Auto-Deploy está ligado.
- O `render.yaml` **não declara `autoDeploy`**. Num serviço criado por Blueprint, o padrão do Render é auto-deploy
  ligado. Os 4 Static Sites de produção não estão no `render.yaml` (foram configurados no painel).
- O `render.yaml` não foi alterado de propósito: se o Blueprint estiver sincronizado, qualquer mudança nele seria
  aplicada à produção no próprio merge.

## 3. Verificações no painel do Render (dependem de você, antes do merge da PR #1)

| # | Onde | O que confirmar | Por quê |
|---|---|---|---|
| R1 | `pedacinho-backend` → Settings → Build & Deploy | Branch = `master`; Auto-Deploy = **"After CI Checks Pass"** (recomendado) ou **Off** durante a janela | Evita publicar um commit com o CI vermelho; com Off, o deploy é manual e controlado |
| R2 | Os 4 Static Sites → Settings | Branch, Root Directory e Auto-Deploy de cada um | O merge também publica os frontends novos (CSP, homologação, acessibilidade) |
| R3 | `pedacinho-backend` → Environment | **`PAYMENT_EVENTS_HMAC_SECRET` existe** (32+ caracteres) | **Obrigatória na versão nova.** Versões antigas não exigiam; sem ela, o deploy não sobe |
| R4 | idem | `JWT_SECRET` e `MONGODB_URI` existem; `SPRING_PROFILES_ACTIVE=prod` | Obrigatórias |
| R5 | idem | **`PAYMENT_PROVIDER` ausente ou vazio**; `APP_PAYMENT_SIMULATION_ALLOWED` ausente; `APP_PAYMENT_ONLINE_CREATION_ENABLED` ausente ou `false` | PIX desligado. `fake` impede a aplicação de subir; `openpix` com criação ligada abriria o PIX |
| R6 | idem | `CORS_ALLOWED_ORIGINS` com as 3 origens de produção e sem `localhost` | Sem isso, os frontends não falam com a API |
| R7 | idem | Decidir `JWT_EXPIRATION_MS` (hoje 1 h por padrão) | Ver risco 5 |
| R8 | `pedacinho-backend` → Events | Anotar o ID e o commit do deploy ativo **agora** | É o ponto de rollback |
| R9 | `pedacinho-backend` → Settings | Health Check Path = `/actuator/health` | Com health check, um deploy que não sobe não substitui o que está no ar (conferir o comportamento do seu plano) |
| R10 | GitHub → Settings → Branches | Proteção da `master` (status checks obrigatórios) | Não foi possível ler com o acesso desta automação |

## 4. Verificação dos dados de produção (somente leitura, antes do merge da PR #1)

```bash
cd e2e && npm ci && cd ..
MONGODB_URI_VERIFICAR='<URI ATUAL de produção>' node scripts/homologacao/verificar-dados-pre-merge.mjs
```

O script não altera nada nem imprime dados pessoais. Ele bloqueia o merge (saída 1) se houver:
- imagens do cardápio em domínio que a nova CSP bloqueia;
- pagamentos gravados pelo gateway simulado (`provider=SANDBOX`, possível se a produção rodou a `master` entre
  23/10 e 06/11/2026);
- ausência de conta OWNER.

Também informa pagamentos ativos, pedidos em `PENDING_PAYMENT` e o prazo do índice TTL.

Compatibilidade dos dados (verificada no código):
- entidades e enums só ganharam campos e valores, nenhum removido ou renomeado;
- índices únicos iguais aos que já existiam, mais um único novo (`idempotency_key_unique`, sparse sobre campo novo);
- CORS aceita qualquer cabeçalho nas três versões, então frontend novo com backend antigo (ou o inverso) não quebra
  a criação de pedidos.

## 5. Riscos de indisponibilidade

| # | Risco | Mitigação |
|---|---|---|
| 1 | `PAYMENT_EVENTS_HMAC_SECRET` ausente → o backend novo não sobe | R3 antes do merge. Com health check, o deploy anterior continua no ar |
| 2 | Deploy de 135 commits de uma vez | Janela fora do horário do restaurante (antes de 11h ou depois de 15h30); R1; smoke logo após |
| 3 | Frontends e backend publicam em momentos diferentes | Compatível nos dois sentidos (seção 4); PIX não é oferecido enquanto o backend não confirmar |
| 4 | Rotação do Atlas antes do deploy com a correção do `collMod` → o segundo start com usuário `readWrite` falha | Rotacionar **somente depois** que o deploy ativo contiver o commit `1cbfbc0` (seção 6) |
| 5 | **Mudança de comportamento na cozinha** (PR #2): com o token vencido, o WebSocket é encerrado e a tela volta ao login. Antes, ela continuava recebendo pedidos sem token válido | Decidir R7. Opção A: manter 1 h e avisar a equipe que o login vale 1 hora. Opção B: `JWT_EXPIRATION_MS=28800000` (8 h, um turno), aceitando que um token vazado vale mais tempo |
| 6 | Render gratuito dormindo | Keep-alive já existe; o primeiro acesso após o deploy pode demorar cerca de 1 min |
| 7 | Imagens externas bloqueadas pela CSP | Seção 4 |

## 6. Correção do `collMod` presente antes da rotação

- Commit `1cbfbc0` (PR #3). Com a ordem da seção 8, ele chega à `master` no merge da PR #1.
- Antes da etapa 1 do `FINALIZACAO-PROJETO.md`, conferir o commit do deploy ativo (Render → Events) e rodar
  `git merge-base --is-ancestor 1cbfbc0 <commit do deploy> && echo contem`.
- Só então trocar a `MONGODB_URI` pela do usuário `readWrite`.
- Enquanto a URI atual não for trocada, a correção não muda nada: o usuário atual já tem os privilégios que a versão
  antiga usava.

## 7. PIX desligado em produção

- Sem `PAYMENT_PROVIDER`, o provedor é `NONE` e `onlineAvailable=false`. O CI comprova isso a cada execução, no smoke
  HTTP em perfil `prod` com `RENDER=true`.
- Comprovado também no jar real: `openpix` sem AppID, sem a chave de criação ou com URL `http` fica indisponível;
  `fake` em `prod` ou no Render não sobe.
- O Customer App só oferece o PIX quando o backend responde `onlineAvailable: true`; o backend recusa pedido online
  com o PIX indisponível (409).
- Depende de R5 no painel.
- Depois do deploy, confirmar com `node scripts/homologacao/verificar.mjs --ambiente prod`
  (linha "disponibilidade do PIX": `onlineAvailable=false`).

## 8. Sequência exata de merges e critérios de rollback

| Passo | Ação | Efeito em produção | Critério para seguir | Rollback |
|---|---|---|---|---|
| 0 | R1–R10 e seção 4 concluídos | nenhum | todos OK | — |
| 1 | Merge da **PR #3** em `claude/gracious-davinci-8no63c` (merge commit) | nenhum | CI da PR #2 (re-executado com os 23 commits) 100% verde | `git revert -m 1 <merge>` na branch, via PR |
| 2 | Merge da **PR #2** em `integration/c2-clean` (merge commit) | nenhum, se nenhum serviço do Render acompanha essa branch (conferir em R1/R2) | CI do push em `integration/c2-clean` e da PR #1 100% verde | revert do merge na branch |
| 3 | Merge da **PR #1** em `master` ("Create a merge commit"), na janela fora do horário | deploy do backend e dos sites, conforme R1/R2 | CI na `master` 100% verde | ver abaixo |
| 4 | Se o Auto-Deploy estiver Off: Manual Deploy do commit de merge | deploy | — | Render → Rollback |
| 5 | Smoke: `node scripts/homologacao/verificar.mjs --ambiente prod` e, com login, `KITCHEN_EMAIL=... KITCHEN_PASSWORD=...` | — | nenhuma FALHA; `onlineAvailable=false` | — |
| 6 | Observar 30 minutos e um pedido de balcão de teste | — | sem 5xx, cozinha recebendo | — |

**Disparo de rollback depois do passo 3/4:** health diferente de `UP` 10 minutos após o deploy, falha no login da
cozinha, erro ao criar pedido de balcão, aumento de 5xx ou erro de autenticação no MongoDB.

**Como fazer o rollback:**
1. Render → Events → Rollback para o deploy anotado em R8. É imediato e não exige git. Confirme no painel se o
   Auto-Deploy foi desligado depois do rollback, para um novo push não republicar a versão com problema.
2. Depois, `git revert -m 1 <merge da PR #1>` na `master`, via PR, para a `master` voltar a refletir o que está
   no ar.

Os dados são compatíveis com o rollback: a versão antiga ignora os campos novos; não há pedidos online nem
pagamentos novos com o PIX desligado; o índice novo é sparse sobre um campo que a versão antiga não grava.

## 9. Parecer

| PR | Parecer | Condição |
|---|---|---|
| #3 | **GO** | Sem efeito em produção; CI verde |
| #2 | **GO** | Sem efeito em produção (confirmar que nenhum serviço do Render acompanha `integration/c2-clean`) |
| #1 | **GO condicionado** | R3, R5 e R7 decididos no painel; seção 4 com saída 0; R1 confirmado; merge na janela fora do horário |

Depois da `master` verde e do smoke (passo 5), seguir para a etapa 1 do `FINALIZACAO-PROJETO.md` (Atlas),
respeitando a seção 6.
