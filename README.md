<div align="center">

<img src="pedacinho-frontend/landing-page/favicon.svg" alt="Rosa, símbolo do Pedacinhos de Maria" width="72">

# Pedacinhos de Maria

**Sistema de pedidos e operação para um restaurante familiar real**

Do cardápio no celular do cliente até a cozinha, em tempo real, com pagamento no balcão ou PIX Copia e Cola.

[![CI](https://github.com/GuilhermeDoSantoss/pedacinhos-de-maria/actions/workflows/backend-tests.yml/badge.svg?branch=master)](https://github.com/GuilhermeDoSantoss/pedacinhos-de-maria/actions/workflows/backend-tests.yml)
![Java 21](https://img.shields.io/badge/Java-21-b8463d)
![Spring Boot 3.5.16](https://img.shields.io/badge/Spring%20Boot-3.5.16-2f7155)
![MongoDB](https://img.shields.io/badge/MongoDB-Atlas-2f7155)
![WebSocket STOMP](https://img.shields.io/badge/WebSocket-STOMP-7a625b)
![PIX](https://img.shields.io/badge/PIX-Copia%20e%20Cola-d9776b)

</div>

---

## Sumário

1. [Apresentação](#apresentação)
2. [O problema real do restaurante](#o-problema-real-do-restaurante)
3. [A solução](#a-solução)
4. [Principais funcionalidades](#principais-funcionalidades)
5. [Assista à demonstração do sistema](#assista-à-demonstração-do-sistema)
6. [Telas dos quatro frontends](#telas-dos-quatro-frontends)
7. [Arquitetura geral](#arquitetura-geral)
8. [Arquitetura do backend](#arquitetura-do-backend)
9. [Fluxo completo de pedidos](#fluxo-completo-de-pedidos)
10. [Pagamento ONLINE e no balcão](#pagamento-online-e-no-balcão)
11. [Tempo real com WebSocket e STOMP](#tempo-real-com-websocket-e-stomp)
12. [PIX com OpenPix e AWS](#pix-com-openpix-e-aws)
13. [MongoDB e persistência](#mongodb-e-persistência)
14. [Aviso por WhatsApp](#aviso-por-whatsapp)
15. [Autenticação e autorização](#autenticação-e-autorização)
16. [Administração e aprovação de contas](#administração-e-aprovação-de-contas)
17. [Segurança e idempotência](#segurança-e-idempotência)
18. [Falhas e recuperação](#falhas-e-recuperação)
19. [Testes automatizados](#testes-automatizados)
20. [CI/CD e deploy](#cicd-e-deploy)
21. [Tecnologias e versões](#tecnologias-e-versões)
22. [Estrutura do repositório](#estrutura-do-repositório)
23. [Como rodar localmente](#como-rodar-localmente)
24. [Variáveis de ambiente](#variáveis-de-ambiente)
25. [Decisões de arquitetura e trade-offs](#decisões-de-arquitetura-e-trade-offs)
26. [Desafios técnicos enfrentados](#desafios-técnicos-enfrentados)
27. [Estado atual e próximos passos](#estado-atual-e-próximos-passos)
28. [Autor](#autor)

---

## Apresentação

O **Pedacinhos de Maria** é o sistema de pedidos de um restaurante familiar de comida caseira. O cliente monta o pedido pelo celular, sem login, e o pedido aparece na tela da cozinha no mesmo instante. A cozinha conduz o preparo, marca o pedido como pronto e pode avisar o cliente pelo WhatsApp.

O projeto é formado por quatro frontends estáticos e um backend em **Java 21 com Spring Boot**, organizado como um monólito modular, com **MongoDB**, **WebSocket/STOMP**, **Spring Security com JWT** e uma integração de pagamento **PIX Copia e Cola** que passa pela **OpenPix** e por uma fila na **AWS**.

| Peça | Quem usa | O que faz |
|---|---|---|
| **Landing Page** | Público | Apresenta o restaurante e leva às outras três aplicações |
| **Customer App** | Clientes | Cardápio, montagem do pedido, pagamento e acompanhamento do status, sem cadastro |
| **Kitchen Dashboard** | Equipe da cozinha | Quadro de pedidos em tempo real, preparo, cronômetro e aviso por WhatsApp; exige conta aprovada |
| **Admin** | Proprietária | Aprova ou recusa as contas da equipe; exige o papel `OWNER` |
| **Backend** | Todos os anteriores | Regras de negócio, persistência, autenticação, tempo real, pagamentos e WhatsApp |

Este README descreve o sistema **como ele existe no código atual**. Onde algo ainda depende de homologação com serviços externos, isso está dito explicitamente (veja [Estado atual e próximos passos](#estado-atual-e-próximos-passos)).

---

## O problema real do restaurante

O restaurante tinha um problema concreto e diário:

- **O cardápio mudava todos os dias** e era explicado de viva voz a cada cliente, com um quadro na porta que precisava ser reescrito.
- **Os pedidos chegavam à cozinha por papel ou de boca**, sem ordem clara, e se perdiam nos horários de pico.
- **Não havia como saber o tempo de cada pedido**: atrasos só eram percebidos quando o cliente reclamava.
- **Avisar que o pedido estava pronto** dependia de alguém chamar o cliente ou ligar para ele.
- **O pagamento acontecia no balcão** em dinheiro, PIX ou cartão, e essa rotina precisava continuar funcionando do mesmo jeito.

A restrição mais importante: a solução precisava ser simples para quem pede (nada de cadastro) e barata de operar para um restaurante pequeno.

---

## A solução

1. O cliente abre o cardápio pelo QR Code, escolhe prato, acompanhamento, extras e bebida, informa nome e horário de retirada e confirma.
2. O backend valida o pedido, recalcula o valor com os preços do cardápio e grava tudo no MongoDB.
3. O pedido aparece **na hora** no quadro da cozinha, pelo WebSocket.
4. A cozinha move o pedido entre *Aguardando*, *Preparando*, *Pronto* e *Entregue*; o cliente acompanha cada mudança no celular.
5. Quando o pedido fica pronto, a cozinha pode enviar um aviso pelo WhatsApp, só para quem consentiu.

O pagamento tem duas modalidades com regras diferentes de propósito:

- **No balcão** (`AT_COUNTER`): dinheiro, PIX presencial, crédito ou débito. O pedido vai direto para a cozinha e é pago no restaurante.
- **Online** (`ONLINE`): somente **PIX Copia e Cola**, exibido no próprio app. O pedido só chega à cozinha depois de uma confirmação de pagamento validada.

---

## Principais funcionalidades

**Cliente**
- Cardápio dinâmico vindo da API, com prato do dia e pratos fixos, fotos, preço e tempo estimado.
- Assistente de pedido em etapas: prato, acompanhamento (quando o prato exige), extras, bebidas, nome, horário de retirada, tipo do pedido, telefone (só para viagem), talher descartável, pagamento e observações.
- Pagamento no balcão nas quatro formas, ou PIX Copia e Cola com botão de copiar e contagem regressiva.
- Acompanhamento do status em tempo real, sem login.
- Mensagens claras quando o backend está acordando ou indisponível, com novas tentativas automáticas.

**Cozinha**
- Login com conta aprovada; a sessão expira junto com o JWT, inclusive no WebSocket.
- Quadro com quatro colunas, atualizado em tempo real, com ressincronização automática.
- Ticket com itens, horário de retirada, tipo do pedido e a situação do pagamento: **"Cobrar no balcão · forma"** ou **"Pago online · PIX"**.
- Cronômetro de preparo calculado no servidor (verde, amarelo e vermelho).
- Aviso por WhatsApp e registro de recusa de avisos.

**Administração**
- Lista das contas da equipe com filtro por situação; aprovar ou recusar cadastros.

**Plataforma**
- PIX com reserva antes da chamada ao provedor, quarentena em caso de dúvida, confirmação verificada no provedor e liberação única para a cozinha.
- Limites de taxa e de tamanho de requisição, cabeçalhos de segurança, CSP nos quatro frontends e logs sem dados pessoais.
- CI com testes de backend, integração com MongoDB, frontends, Lambdas, infraestrutura e E2E local em navegador.

---

## Assista à demonstração do sistema

<div align="center">

![Prévia em velocidade 2x: pedido no balcão confirmado no celular, recebido pela cozinha, em preparo, pronto e com aviso por WhatsApp](docs/assets/readme/video/previa.gif)

*Prévia em velocidade 2×: do pedido no balcão até o aviso de pronto.*

Escolha a versão do vídeo completo (MP4, 1920×1080, 3 min). Clique na capa para abrir:

| Com legendas de narração | Sem legendas |
|:---:|:---:|
| [![Vídeo de demonstração com legendas de narração sincronizadas (3 minutos)](docs/assets/readme/video/capa-com-legendas.png)](docs/assets/readme/video/pedacinhos-de-maria-com-legendas.mp4?raw=true) | [![Vídeo de demonstração sem legendas de narração (3 minutos)](docs/assets/readme/video/capa-sem-legendas.png)](docs/assets/readme/video/pedacinhos-de-maria-sem-legendas.mp4?raw=true) |
| **[Baixar com legendas (7,8 MB)](docs/assets/readme/video/pedacinhos-de-maria-com-legendas.mp4?raw=true)** | **[Baixar sem legendas (6,9 MB)](docs/assets/readme/video/pedacinhos-de-maria-sem-legendas.mp4?raw=true)** |
| A narração aparece como legenda, sincronizada com cada cena. | Mantém só os títulos curtos de cena, para narrar com a própria voz. |

[Roteiro de narração com tempos](docs/assets/readme/video/pedacinhos-de-maria-roteiro-narracao.md) · [Legendas em SRT](docs/assets/readme/video/pedacinhos-de-maria-legendas.srt)

</div>

O vídeo mostra o sistema funcionando de ponta a ponta, com o celular do cliente e a tela da cozinha lado a lado:

1. Landing Page.
2. Cliente abre o cardápio e monta o pedido: prato, acompanhamento, extra e bebida, com o total.
3. Dados mínimos e escolha do **pagamento no balcão**.
4. Pedido confirmado e **recebido pela cozinha na hora**, com o documento real gravado no MongoDB.
5. Cozinha inicia o preparo, marca como pronto e aciona o aviso por WhatsApp; o status muda no celular do cliente.
6. Pedido **ONLINE com PIX Copia e Cola**: o pedido não aparece na cozinha até a confirmação; depois do evento de pagamento, chega ao quadro como "Pago online · PIX".

> **Como foi gravado.** Interface real, gravada com Playwright e Chromium sobre o sistema rodando localmente: backend Spring Boot, MongoDB, fila SQS local (ElasticMQ), as duas Lambdas e o WebSocket reais. A **OpenPix e a API da Meta são simuladas**, então nenhum pagamento ou mensagem real acontece, e os dados são fictícios. O roteiro de gravação está em [`scripts/docs/demo/`](scripts/docs/demo/) e pode ser repetido; as legendas são geradas e validadas por [`legendar-video.py`](scripts/docs/demo/legendar-video.py) (no máximo 2 linhas, leitura confortável, sem cobrir a interface).

> O GitHub não reproduz MP4 dentro do README: a capa abre o arquivo para assistir no navegador ou baixar.

---

## Telas dos quatro frontends

Capturas feitas com o sistema real rodando localmente, com dados fictícios e provedores simulados ([roteiro](scripts/docs/demo/capturar-telas.mjs)). As fotos dos pratos são as do próprio restaurante, que fazem parte do repositório.

### Landing Page

<img src="docs/assets/readme/telas/01-landing.png" alt="Landing Page do Pedacinhos de Maria" width="100%">

### Customer App, no celular

| Cardápio | Acompanhamento | Bebidas e total |
|:---:|:---:|:---:|
| <img src="docs/assets/readme/telas/02-cliente-cardapio.png" alt="Cardápio com pratos, fotos, preços e tempo estimado" width="230"> | <img src="docs/assets/readme/telas/03-cliente-acompanhamento.png" alt="Escolha do acompanhamento" width="230"> | <img src="docs/assets/readme/telas/04-cliente-bebidas-e-total.png" alt="Escolha da bebida com o total estimado" width="230"> |

| Pagamento no balcão | Pedido confirmado | Pedido pronto |
|:---:|:---:|:---:|
| <img src="docs/assets/readme/telas/05-cliente-pagamento-balcao.png" alt="As quatro formas de pagamento no balcão" width="230"> | <img src="docs/assets/readme/telas/06-cliente-pedido-confirmado.png" alt="Confirmação com o código do pedido e o resumo" width="230"> | <img src="docs/assets/readme/telas/07-cliente-status-pronto.png" alt="Status pronto para retirada e aviso de pagamento no balcão" width="230"> |

| PIX Copia e Cola (OpenPix simulada) |
|:---:|
| <img src="docs/assets/readme/telas/08-cliente-pix-copia-e-cola.png" alt="Tela do PIX Copia e Cola com botão de copiar e contagem regressiva" width="230"> |

A tela do pedido pronto mostra "Pague no balcão do restaurante. Pagamento ainda não realizado.": o pedido de balcão **nunca** é marcado como pago pelo sistema.

### Kitchen Dashboard

| Novo pedido chegando | Em preparo |
|:---:|:---:|
| <img src="docs/assets/readme/telas/10-cozinha-novo-pedido.png" alt="Quadro da cozinha com o novo pedido destacado em Aguardando" width="100%"> | <img src="docs/assets/readme/telas/11-cozinha-em-preparo.png" alt="Pedido movido para a coluna Preparando" width="100%"> |

| Pronto, com aviso por WhatsApp | Login da cozinha |
|:---:|:---:|
| <img src="docs/assets/readme/telas/12-cozinha-pronto.png" alt="Pedido na coluna Pronto com o botão Avisar no WhatsApp" width="100%"> | <img src="docs/assets/readme/telas/09-cozinha-login.png" alt="Tela de login da cozinha" width="100%"> |

### Admin

<img src="docs/assets/readme/telas/13-admin-contas.png" alt="Painel administrativo com contas aprovadas e pendentes" width="100%">

---

## Arquitetura geral

```mermaid
flowchart TB
    subgraph Render["Render"]
        direction LR
        LAND["Landing Page<br/>site estático"]
        CUST["Customer App<br/>site estático"]
        KIT["Kitchen Dashboard<br/>site estático"]
        ADM["Admin<br/>site estático"]
        API["Backend<br/>Java 21 + Spring Boot<br/>Docker"]
    end

    subgraph AWS["AWS"]
        direction LR
        GW["API Gateway<br/>HTTP API"]
        LW["Lambda Webhook<br/>valida RSA-SHA256"]
        Q[["SQS payment-events"]]
        DLQ[["DLQ<br/>após 5 tentativas"]]
        LC["Lambda Consumer<br/>assina HMAC"]
    end

    DB[("MongoDB Atlas")]
    PIX["OpenPix<br/>PIX Copia e Cola"]
    META["Meta<br/>WhatsApp Cloud API"]
    GH["GitHub Actions<br/>CI e keep-alive"]

    LAND -.->|links| CUST
    LAND -.->|links| KIT
    LAND -.->|links| ADM
    CUST -->|REST sem login| API
    CUST <-.->|STOMP /topic/order-status| API
    KIT -->|REST + JWT| API
    KIT <-.->|STOMP /topic/kitchen-orders| API
    ADM -->|REST + JWT OWNER| API
    API -->|leitura e escrita| DB
    API -->|cria e consulta cobrança| PIX
    PIX -->|webhook| GW
    GW --> LW
    LW -->|mensagem| Q
    Q --> LC
    Q -.->|falhas repetidas| DLQ
    LC -->|POST /internal/payments + HMAC| API
    API -->|mensagem de pedido pronto| META
    META -->|webhook de status e recusa| API
    GH -.->|GET /internal/keep-alive| API
```

| Ligação | Tipo | Detalhe |
|---|---|---|
| Frontends → backend | REST (HTTP/JSON) | Cliente sem autenticação; cozinha e admin com `Authorization: Bearer <JWT>` |
| Backend → frontends | WebSocket/STOMP | Cozinha em `/topic/kitchen-orders` (autenticado); cliente em `/topic/order-status/{código}` |
| OpenPix → backend | Webhook assíncrono | Passa por API Gateway, Lambda, SQS e Lambda antes de chegar ao backend |
| Lambda Consumer → backend | REST interno | `POST /internal/payments/{paymentId}/events` com HMAC-SHA256 |
| Backend → Meta | REST | Envio do modelo de mensagem "pedido pronto" |
| Meta → backend | Webhook | Status de entrega e pedidos de "parar" respondidos pelo cliente |

Decisões de fundo: **um único backend** (o volume de um restaurante não justifica microsserviços), **quatro frontends estáticos sem build** (custo zero de hospedagem e nenhum framework para manter) e a **entrada do webhook financeiro na AWS** (veja [PIX com OpenPix e AWS](#pix-com-openpix-e-aws)).

---

## Arquitetura do backend

O backend é **um único aplicativo Spring Boot organizado por módulo de negócio**. Cada módulo tem suas próprias camadas (controller, serviço, domínio, repositório). Não é uma Clean Architecture formal: as portas e adaptadores explícitos aparecem apenas nas integrações externas (gateways de pagamento e envio de WhatsApp), onde trocar o fornecedor é um requisito real.

```mermaid
flowchart TB
    subgraph web["Entrada"]
        CTRL["Controllers REST<br/>OrderController, KitchenOrderController,<br/>PaymentController, AdminUserController..."]
        STOMPIN["WebSocketConfig +<br/>StompAuthChannelInterceptor"]
        FILTERS["Filtros: JWT, HMAC interno,<br/>limite de taxa, tamanho de corpo, warm-up"]
    end

    subgraph modules["Módulos (src/main/java/com/pedacinhodemaria/modules)"]
        AUTH["auth<br/>RegisterUserUseCase, AuthenticateUserUseCase,<br/>ApproveUserUseCase, JwtService"]
        MENU["menu<br/>MenuService, SideDishService,<br/>ExtraService, DrinkService"]
        ORDER["order<br/>CreateOrderUseCase, UpdateOrderStatusUseCase,<br/>ConfirmOrderPaymentUseCase, OrderTimerService,<br/>SendOrderReadyWhatsAppMessageUseCase"]
        PAY["payment<br/>CreatePaymentUseCase, PaymentChargeCreator,<br/>ProcessPaymentEventUseCase, PaymentRecoveryService"]
        HEALTH["health<br/>KeepAliveController"]
    end

    subgraph ports["Integrações e publicação de eventos"]
        GWP["PaymentGateway<br/>OpenPix, Mercado Pago legado,<br/>simulado só em dev/test"]
        WAP["WhatsAppMessageSender<br/>Cloud API ou desligado"]
        PUB["OrderEventPublisher<br/>broker STOMP"]
    end

    SHARED["shared<br/>GlobalExceptionHandler, ApiError, LogMasking"]
    REPO[("Repositórios Spring Data<br/>e MongoTemplate")]

    CTRL --> AUTH & MENU & ORDER & PAY
    FILTERS --> CTRL
    STOMPIN --> AUTH
    ORDER -->|itens e preços| MENU
    ORDER -->|disponibilidade do online| PAY
    PAY -->|confirma e libera o pedido| ORDER
    PAY --> GWP
    ORDER --> WAP
    ORDER --> PUB
    AUTH & MENU & ORDER & PAY --> REPO
    AUTH & MENU & ORDER & PAY -.-> SHARED
```

| Módulo | Responsabilidade | Classes principais |
|---|---|---|
| `auth` | Cadastro, login, JWT, aprovação de contas | `RegisterUserUseCase`, `AuthenticateUserUseCase`, `ApproveUserUseCase`, `RejectUserUseCase`, `JwtService` |
| `menu` | Cardápio somente leitura | `MenuService`, `SideDishService`, `ExtraService`, `DrinkService`, mappers MapStruct |
| `order` | Pedido, status, cronômetro, tempo real e WhatsApp | `CreateOrderUseCase`, `UpdateOrderStatusUseCase`, `ConfirmOrderPaymentUseCase`, `OrderTimerService`, `OrderEventPublisher` |
| `payment` | PIX online, reserva, confirmação e recuperação | `PaymentChargeCreator`, `ProcessPaymentEventUseCase`, `PaymentReconciliationService`, `PaymentRecoveryScheduler`, `PaymentOperationsRunner` |
| `health` | Endpoint leve para o keep-alive | `KeepAliveController` |
| `config` | Segurança, WebSocket, índices, seeders, seleção do provedor | `SecurityConfig`, `MongoIndexInitializer`, `OwnerSeeder`, `PaymentProviderSelection`, `ClockConfig` |
| `shared` | Erros e mascaramento de logs | `GlobalExceptionHandler`, `ApiError`, `LogMasking` |

Dentro de cada módulo:

- **Controller**: só traduz HTTP; nenhuma regra de negócio.
- **Caso de uso**: uma classe por operação (`CreateOrderUseCase`, `ApproveUserUseCase`...).
- **Domínio**: parte das regras vive nos próprios tipos; `OrderStatus` e `PaymentStatus` sabem quais transições são permitidas.
- **Repositório**: interfaces Spring Data e, onde é preciso atomicidade, `MongoTemplate` com atualizações condicionais.

---

## Fluxo completo de pedidos

### Pedido no balcão

```mermaid
sequenceDiagram
    autonumber
    actor C as Cliente
    participant APP as Customer App
    participant API as Spring Boot
    participant DB as MongoDB
    participant WS as Broker STOMP
    participant K as Kitchen Dashboard

    C->>APP: Escolhe prato, acompanhamento, extras e bebida
    APP->>API: GET /api/v1/menu, /side-dishes, /extras, /drinks
    C->>APP: Pagar no balcão e escolhe dinheiro, PIX, crédito ou débito
    APP->>API: POST /api/v1/orders com paymentMode AT_COUNTER e Idempotency-Key
    API->>API: Valida horário 11:00-15:30, itens ativos e telefone se for para viagem
    API->>API: Copia os preços do cardápio e recalcula o total
    API->>DB: Grava o pedido com status RECEIVED e a forma escolhida
    Note over API,DB: Nenhuma cobrança, nenhum webhook e nenhum documento em payments
    API->>WS: Publica em /topic/kitchen-orders
    WS-->>K: Ticket aparece em Aguardando com "Cobrar no balcão"
    API-->>APP: 201 com o código do pedido
    APP->>WS: Assina /topic/order-status/{código}
    K->>API: PATCH /api/v1/kitchen/orders/{código}/status PREPARING
    API-->>APP: Status Preparando, pelo WebSocket
    K->>API: PATCH status READY
    API-->>APP: Status Pronto para retirada
    C->>C: Paga no restaurante
```

1. O cliente envia o pedido com uma **chave de idempotência**: um toque duplo ou uma nova tentativa depois de um timeout devolve o mesmo pedido em vez de criar outro.
2. O backend valida o horário de retirada (11:00 às 15:30, no fuso `America/Sao_Paulo`, nunca no passado), os itens ativos e o telefone dos pedidos para viagem.
3. Os preços são **copiados para o pedido**: se o cardápio mudar depois, o pedido mantém o valor com que foi feito.
4. O código do pedido é gerado com `SecureRandom`: `PM-` seguido de 8 caracteres de um alfabeto de 31 símbolos sem caracteres ambíguos (por exemplo `PM-K7R2M9QX`).
5. A publicação no WebSocket é de melhor esforço: se o broker falhar, o pedido continua gravado e a cozinha o recebe na ressincronização.

### Estados do pedido e do pagamento

O ciclo do **pedido** e o ciclo **financeiro** são separados. Um pedido de balcão nunca tem documento de pagamento.

```mermaid
stateDiagram-v2
    direction LR
    state "Pedido (OrderStatus)" as pedido {
        [*] --> PENDING_PAYMENT: online com PIX
        [*] --> RECEIVED: balcão
        PENDING_PAYMENT --> RECEIVED: pagamento confirmado
        PENDING_PAYMENT --> CANCELLED
        RECEIVED --> PREPARING: cozinha inicia
        RECEIVED --> CANCELLED
        PREPARING --> READY: cozinha marca pronto
        PREPARING --> CANCELLED
        READY --> DELIVERED: entregue
        DELIVERED --> [*]
        CANCELLED --> [*]
    }
```

```mermaid
stateDiagram-v2
    direction LR
    state "Pagamento online (PaymentStatus)" as pagamento {
        [*] --> CREATED: reserva gravada antes do provedor
        CREATED --> PENDING: cobrança criada na OpenPix
        CREATED --> FAILED
        CREATED --> CANCELLED
        PENDING --> PAID: confirmado na consulta ao provedor
        PENDING --> EXPIRED: PIX venceu
        PENDING --> FAILED
        PENDING --> CANCELLED
        PAID --> REFUNDED
        PAID --> [*]
        EXPIRED --> [*]
        FAILED --> [*]
        CANCELLED --> [*]
        REFUNDED --> [*]
    }
```

As transições ficam no próprio enum (`OrderStatus.canTransitionTo` e `PaymentStatus`). A passagem de `PENDING_PAYMENT` para `RECEIVED` é uma atualização condicional no MongoDB, feita só por `ConfirmOrderPaymentUseCase`: por mais que o mesmo evento chegue várias vezes, o pedido é liberado para a cozinha uma única vez. Um `PAID` que chega depois de `FAILED`, `EXPIRED` ou `CANCELLED` não reabre nada: é registrado como anomalia para revisão.

**Cronômetro de preparo.** `OrderTimerService` varre os pedidos `RECEIVED` e `PREPARING` a cada 15 segundos e calcula o estado a partir do horário de criação e do tempo de preparo do prato: verde, amarelo nos últimos 10 minutos e vermelho quando o tempo estoura. O estado nunca é gravado, então recarregar a tela sempre mostra o valor correto.

---

## Pagamento ONLINE e no balcão

As duas modalidades têm regras diferentes de propósito. A referência completa, com o código e os testes de cada regra, está em [`docs/business-rules/REGRAS-DE-PAGAMENTO.md`](docs/business-rules/REGRAS-DE-PAGAMENTO.md).

| | No balcão (`AT_COUNTER`) | Online (`ONLINE`) |
|---|---|---|
| Formas aceitas | Dinheiro, PIX presencial, crédito, débito | **Somente PIX Copia e Cola** |
| Onde paga | No restaurante | No app do banco, com o código copiado no site |
| Redirecionamento | Não se aplica | Nenhum: sem checkout externo; QR Code não é necessário |
| Status ao criar | `RECEIVED` | `PENDING_PAYMENT` |
| Chega à cozinha | **Na hora** | Só depois da confirmação financeira validada |
| Integração financeira | **Nenhuma**: sem cobrança, sem webhook, sem gateway | Cobrança na OpenPix, webhook assinado e consulta ao provedor |
| Registro do pagamento | Só a forma escolhida; **nunca marcado como pago** | Documento em `payments`, de `CREATED` até `PAID` |
| Sem provedor configurado | Funciona normalmente | Recusado (409) e nada é gravado |
| Ticket da cozinha | "Cobrar no balcão · Dinheiro" | "Pago online · PIX" |

Regras que o backend impõe, não só a interface:

- Pedido `ONLINE` com dinheiro, crédito ou débito é recusado com `400` antes de gravar qualquer coisa.
- Pedido online não aparece em `GET /api/v1/kitchen/orders`, não é publicado no WebSocket e a cozinha não consegue mudar o status dele.
- Pedir uma cobrança PIX para um pedido de balcão é recusado.
- A resposta da cobrança traz o `copyPaste` e nenhuma URL de checkout; o app nunca redireciona.
- O integrador Mercado Pago que existiu antes ficou só para consultar e cancelar cobranças antigas: ele não cria cobranças novas e não aparece para o cliente.

---

## Tempo real com WebSocket e STOMP

O backend expõe `/ws` (WebSocket nativo, usado pelos frontends com um cliente STOMP próprio) e `/ws-sockjs` (mesmo broker, com fallback SockJS). O broker é o simples do Spring, com destinos em `/topic`.

| Tópico | Quem assina | Regra |
|---|---|---|
| `/topic/kitchen-orders` | Kitchen Dashboard | Exige sessão autenticada no CONNECT com papel `KITCHEN` ou `OWNER` |
| `/topic/order-status/{código}` | Customer App | Sem login, mas no máximo **3 códigos por sessão STOMP** |

`StompAuthChannelInterceptor` faz a autorização:

- **CONNECT**: o token é opcional (o cliente não tem login), mas um token inválido derruba a conexão.
- **SUBSCRIBE**: cada destino é autorizado; destinos fora da lista são recusados, assim como `SEND` vindo do navegador.
- **Expiração**: a validade do JWT fica guardada na sessão. Quando o token vence, a sessão para de receber mensagens e recebe um `ERROR "Sessão expirada"`.
- **Limite de assinaturas**: o código do pedido funciona como um token de acesso ao status. O limite por sessão impede que uma conexão aberta seja usada para varrer códigos em alta velocidade.

**Por que WebSocket para a cozinha.** A cozinha precisa ver o pedido no instante em que ele é feito, e o volume é pequeno. Consultar a API a cada poucos segundos atrasaria o ticket e geraria tráfego constante; o WebSocket entrega o evento uma vez, assim que acontece.

**Recuperação.** O painel da cozinha não confia só no WebSocket:

- reconecta sozinho com espera crescente (1, 2, 4, 8, 16 e até 30 s);
- a cada conexão, relê a lista de pedidos **duas vezes**: a segunda leitura cobre o pedido liberado no intervalo entre a primeira leitura e a assinatura ficar ativa;
- a cada 60 s faz uma ressincronização de segurança, que também detecta token vencido e volta ao login.

---

## PIX com OpenPix e AWS

```mermaid
sequenceDiagram
    autonumber
    actor C as Cliente
    participant APP as Customer App
    participant API as Spring Boot
    participant DB as MongoDB
    participant OP as OpenPix
    participant GW as API Gateway
    participant LW as Lambda Webhook
    participant Q as SQS
    participant LC as Lambda Consumer
    participant K as Kitchen Dashboard

    C->>APP: Escolhe "Pagar agora com PIX"
    APP->>API: POST /api/v1/orders com paymentMode ONLINE e PIX
    API->>DB: Pedido PENDING_PAYMENT, fora da cozinha
    APP->>API: POST /api/v1/orders/{código}/payment
    API->>DB: Reserva o pagamento como CREATED antes de chamar o provedor
    API->>OP: POST /api/v1/charge, correlationID igual ao paymentId
    OP-->>API: brCode do PIX Copia e Cola
    API->>DB: Pagamento PENDING
    API-->>APP: copyPaste e prazo, sem URL de checkout
    APP-->>C: Código PIX com botão Copiar
    C->>OP: Paga no app do banco
    OP->>GW: Webhook OPENPIX:CHARGE_COMPLETED
    GW->>LW: Corpo bruto e cabeçalho x-webhook-signature
    LW->>LW: Valida RSA-SHA256 com a chave pública da OpenPix
    LW->>Q: Evento normalizado PAYMENT_APPROVED
    Q->>LC: Entrega, com até 5 tentativas antes da DLQ
    LC->>API: POST /internal/payments/{id}/events com X-Signature e X-Timestamp
    API->>API: Confere o HMAC-SHA256 e a janela de 60 s
    API->>OP: Consulta a cobrança e confere referência, valor e moeda
    API->>DB: PAID, idempotente por providerEventId
    API->>DB: Pedido PENDING_PAYMENT para RECEIVED, uma única vez
    API->>K: /topic/kitchen-orders, ticket "Pago online · PIX"
    API-->>APP: Status pago pelo WebSocket e pela consulta periódica
```

Pontos de projeto:

- **O evento é só um gatilho.** Mesmo com assinatura e HMAC válidos, o backend só marca `PAID` depois de consultar a cobrança na OpenPix e conferir referência, valor e moeda. Um evento que o provedor não confirma responde `409` e nunca libera o pedido.
- **Dois segredos diferentes.** A assinatura RSA protege o caminho OpenPix → Lambda; o HMAC protege Lambda → backend. Um não substitui o outro ([ADR 0004](docs/adr/0004-two-separate-hmac-secrets.md)).
- **Fila padrão, sem garantia de entrega única.** A SQS padrão pode entregar o mesmo evento mais de uma vez; quem garante o efeito único é o backend ([ADR 0001](docs/adr/0001-sqs-standard-no-exactly-once.md)).
- **A regra financeira fica no Spring.** As Lambdas não decidem nada sobre o pedido: validam, normalizam e entregam ([ADR 0003](docs/adr/0003-financial-rule-stays-in-spring.md)).
- **Tempo de espera dimensionado para o Render.** O timeout da fila e as tentativas consideram o tempo que o backend leva para acordar ([ADR 0006](docs/adr/0006-sqs-timeout-sizing-render-coldstart.md)).

**Recursos AWS** (declarados em [`infra/template.yaml`](infra/template.yaml), AWS SAM):

| Recurso | Configuração |
|---|---|
| `WebhookApi` | HTTP API, rota `POST /webhooks/openpix`, limite de 10 de rajada e 5 por segundo |
| `WebhookFunction` | Node.js 22, arm64, 128 MB, 10 s; corpo de até 256 KiB |
| `PaymentEventsQueue` | SQS padrão, visibilidade de 60 s, 4 dias de retenção, `maxReceiveCount` 5 |
| `PaymentEventsDlq` | DLQ com 14 dias de retenção |
| `ConsumerFunction` | Lote de 1 mensagem, concorrência máxima 2, timeout de 8 s na chamada ao backend |
| Alarmes | DLQ com mensagem, 5xx no webhook, HMAC recusado pelo backend e evento parado há mais de 10 min; avisos por SNS/e-mail |

---

## MongoDB e persistência

MongoDB Atlas em produção; nos testes e no E2E local, um MongoDB 7 descartável em Docker. Os índices são criados e mantidos por `MongoIndexInitializer` na inicialização (a criação automática do Spring Data está desligada).

| Coleção | Conteúdo | Índices |
|---|---|---|
| `meals`, `side_dishes`, `extras` | Cardápio | `active` + `displayOrder` |
| `drinks` | Bebidas | — |
| `orders` | Pedido com cópia dos nomes e preços de cada item, consentimento de WhatsApp embutido | Único em `order_code`; único e esparso em `idempotency_key`; **TTL** em `createdAt` |
| `payments` | Pagamento online com o histórico de eventos embutido | Único em `payment_id`; **único parcial** em `order_code` para status `CREATED` ou `PENDING` |
| `users` | Contas da equipe | Único em `email` |
| `ready_notifications` | Avisos de WhatsApp enviados (chave = código do pedido) | TTL opcional em `claimedAt` |
| `whatsapp_opt_outs` | Telefones que pediram para não receber avisos | — (recusa permanente, de propósito) |

- **Retenção:** os pedidos expiram depois de `ORDER_RETENTION_DAYS` (padrão 30). Quando o valor muda, o índice TTL é ajustado com `collMod`, e só nesse caso; assim a aplicação roda com um usuário que tem apenas `readWrite`.
- **Um pagamento ativo por pedido:** o índice único parcial impede duas cobranças abertas para o mesmo pedido, mesmo com requisições simultâneas.
- **Imagens:** o banco guarda só o caminho relativo da foto (`uploads/images/...`), servida pelo próprio Customer App. Nenhum binário vai para o MongoDB.
- **Conexão:** pool de 20 conexões e timeouts explícitos (`MongoClientConfig`), para falhar rápido em vez de travar requisições quando o banco está indisponível.

**Por que MongoDB.** O pedido é um documento: itens, preços copiados, consentimento e status ficam juntos e são lidos juntos. O pagamento carrega o histórico de eventos no próprio documento. As garantias que importam (pedido único por chave, um pagamento ativo por pedido, liberação única) vêm de índices únicos e de atualizações condicionais atômicas, que o MongoDB faz bem. O Atlas tem camada gratuita e é gerenciado, o que importa para um restaurante pequeno.

---

## Aviso por WhatsApp

```mermaid
flowchart TD
    A["Ticket em Pronto<br/>pedido para viagem com telefone"] --> B["Cozinha clica em<br/>Avisar no WhatsApp"]
    B --> C["POST /api/v1/orders/{código}/whatsapp-ready-message<br/>KITCHEN ou OWNER"]
    C --> D{"WhatsApp ligado?<br/>APP_WHATSAPP_ENABLED"}
    D -- não --> E["503: aviso indisponível"]
    D -- sim --> F{"Pedido READY e com<br/>consentimento válido?"}
    F -- não --> G["409 ou 422 com motivo"]
    F -- sim --> H{"Telefone com recusa<br/>registrada?"}
    H -- sim --> G
    H -- não --> I["Reserva atômica em ready_notifications<br/>impede envio duplicado"]
    I --> J["WhatsAppMessageSender<br/>porta"]
    J --> K["WhatsAppCloudApiMessageSender<br/>adaptador, HttpClient do JDK"]
    K --> L["Meta WhatsApp Cloud API<br/>modelo pedido_pronto_retirada"]
    L --> M["Resultado gravado: ACCEPTED, REJECTED ou UNKNOWN"]
    L -.->|webhook assinado| N["Status de entrega e respostas como parar"]
    N --> O["Atualiza a entrega ou registra a recusa"]
```

- **O envio é manual**, por decisão de produto: a cozinha decide quando o pedido está realmente pronto. Não existe envio automático.
- **Consentimento:** o cliente marca o aceite no próprio pedido; o texto aceito tem versão (`v1`) e fica gravado como evidência.
- **Recusa:** a equipe pode registrar a recusa pelo ticket ou pelo código do pedido, e o cliente pode responder "parar" no WhatsApp. A recusa vale para o telefone e é permanente.
- **Sem duplicidade:** um aviso aceito pela API não é reenviado sem confirmação explícita de quem pediu o reenvio.
- **"Aceito" não é "entregue":** `ACCEPTED` significa que a API da Meta aceitou a mensagem. A entrega real só é conhecida pelo webhook de status.
- **Estado:** implementado e testado com um simulador da API da Meta. O envio real **ainda não foi homologado** (falta configurar a conta da Meta e aprovar o modelo de mensagem).

---

## Autenticação e autorização

```mermaid
sequenceDiagram
    autonumber
    actor F as Funcionário
    actor D as Proprietária
    participant APP as Kitchen Dashboard
    participant ADM as Admin
    participant API as Spring Boot
    participant DB as MongoDB

    F->>APP: Cria acesso com nome, e-mail e senha
    APP->>API: POST /api/v1/auth/register
    API->>DB: Conta KITCHEN com status PENDING e senha em BCrypt
    F->>API: Tenta entrar
    API-->>F: 401 genérico, igual ao de senha errada
    D->>ADM: Entra com a conta OWNER
    ADM->>API: GET /api/v1/admin/users?status=PENDING
    D->>ADM: Aprova o cadastro
    ADM->>API: PATCH /api/v1/admin/users/{id}/approve
    API->>DB: Status APPROVED
    F->>APP: Entra
    APP->>API: POST /api/v1/auth/login
    API-->>APP: JWT válido por 1 hora
    APP->>API: GET /api/v1/kitchen/orders com Bearer JWT
    APP->>API: CONNECT STOMP com o JWT e SUBSCRIBE /topic/kitchen-orders
```

| Rota | Acesso |
|---|---|
| `GET /api/v1/menu`, `/side-dishes`, `/extras`, `/drinks` | Público |
| `POST /api/v1/orders`, `GET /api/v1/orders/{código}`, pagamento do pedido, disponibilidade do online | Público |
| `POST /api/v1/auth/register`, `POST /api/v1/auth/login` | Público, com limite de taxa |
| `/api/v1/kitchen/**`, aviso e recusa de WhatsApp | `KITCHEN` ou `OWNER` |
| `/api/v1/admin/**` | Só `OWNER` |
| `POST /internal/payments/**` | Só com HMAC válido |
| `/webhooks/whatsapp` | Só com assinatura válida da Meta |
| `/actuator/health`, `/internal/keep-alive` | Público, sem detalhes internos |
| Qualquer outra rota | Negada (`denyAll`) |

- **Papéis:** `KITCHEN` (equipe) e `OWNER` (proprietária). Nenhum cadastro público escolhe o papel: todo cadastro nasce `KITCHEN` e `PENDING`.
- **A primeira conta `OWNER`** é criada por `OwnerSeeder` na inicialização, a partir de `OWNER_EMAIL` e `OWNER_PASSWORD`, e só se ainda não existir nenhuma. Ele nunca sobrescreve uma conta existente.
- **Falha de login sempre responde `401` genérico**, seja senha errada, conta pendente ou recusada: a API não revela quais contas existem.
- **Sem sessão no servidor:** Spring Security com JWT (`io.jsonwebtoken`), sessões `STATELESS`, autenticação anônima desligada (assim uma requisição sem token recebe `401`, e não `403`).

---

## Administração e aprovação de contas

| Método e rota | Efeito |
|---|---|
| `GET /api/v1/admin/users?status=PENDING\|APPROVED\|REJECTED` | Lista as contas, com filtro opcional |
| `PATCH /api/v1/admin/users/{id}/approve` | `PENDING` → `APPROVED` |
| `PATCH /api/v1/admin/users/{id}/reject` | `PENDING` → `REJECTED` |

Só uma conta `PENDING` pode ser aprovada ou recusada; processar de novo uma conta já decidida é recusado. Isso evita, por exemplo, que um clique duplo aprove e recuse a mesma pessoa. A decisão acontece dentro do sistema, sem mensagem externa nem token enviado por outro canal.

---

## Segurança e idempotência

| Ameaça | Proteção |
|---|---|
| Pedido duplicado por toque duplo ou nova tentativa | Cabeçalho `Idempotency-Key` + índice único; a mesma chave com outro conteúdo é recusada (`409`) |
| Cobrança PIX duplicada | Reserva gravada antes do provedor, `correlationID` = `paymentId`, índice único parcial por pedido e quarentena em caso de dúvida |
| Evento de pagamento falso | RSA-SHA256 na Lambda, HMAC-SHA256 no backend e consulta à OpenPix antes de marcar `PAID` |
| Replay do evento interno | Janela de 60 s no `X-Timestamp`; efeito idempotente por `providerEventId` |
| Liberação duplicada na cozinha | Atualização condicional `PENDING_PAYMENT` → `RECEIVED` |
| Força bruta no login | 10 tentativas por minuto por e-mail e 30 por minuto no total, sem bloquear quem já entrou nas últimas 24 h |
| Abuso de cadastro e de cobrança | 10 cadastros por minuto; 6 criações e 60 consultas de pagamento por minuto por pedido |
| Corpo de requisição gigante | 8 KiB no login e cadastro, 16 KiB no pedido, 64 KiB no evento interno |
| Varredura de códigos de pedido | Código aleatório de 8 caracteres e no máximo 3 assinaturas por sessão STOMP |
| Token roubado na cozinha | JWT de 1 h; o WebSocket encerra a sessão quando o token vence |
| Clickjacking e sniffing | `X-Frame-Options: DENY`, `X-Content-Type-Options: nosniff`, `Referrer-Policy`, `Permissions-Policy` |
| Origem não autorizada | CORS só para as origens de `CORS_ALLOWED_ORIGINS`, sem domínio fixo no código |
| Script injetado nos frontends | CSP em cada `index.html`: só scripts do próprio site |
| Dados pessoais em logs | `LogMasking` mascara e-mails; o código do pedido aparece mascarado nos logs de WhatsApp e o telefone nunca é registrado |
| Gateway simulado em produção | O provedor `fake` não inicializa no perfil `prod` nem no Render |
| Credenciais no código | Todos os segredos vêm de variáveis de ambiente, sem valor padrão; o perfil `prod` não tem segredos |

A criação de pedido **não** tem limite de taxa, por decisão: um limite por IP bloquearia clientes atrás da mesma rede do restaurante. A proteção ali é a validação de negócio e a idempotência.

---

## Falhas e recuperação

```mermaid
flowchart TB
    subgraph cobranca["Criação da cobrança"]
        direction LR
        A1["Reserva CREATED gravada"] --> A2{"OpenPix respondeu?"}
        A2 -- sim --> A3["PENDING com o PIX"]
        A2 -- "erro ou timeout" --> A4["Quarentena:<br/>sem nova chamada automática"]
        A4 --> A5["Runner p4-ops<br/>inspect, adopt, close<br/>escrita só com confirmação"]
    end

    subgraph evento["Evento de pagamento"]
        direction LR
        B1["Webhook"] --> B2{"Assinatura RSA válida?"}
        B2 -- não --> B3["401, nada entra na fila"]
        B2 -- sim --> B4["SQS"]
        B4 --> B5{"Backend aceitou?"}
        B5 -- "falha, 401, 409 ou timeout" --> B6["Nova entrega pela fila"]
        B6 --> B5
        B6 -- "5 falhas" --> B7["DLQ + alarme"]
        B7 --> B8["Corrigir a causa e reenviar"]
        B5 -- sim --> B9{"Evento já aplicado?"}
        B9 -- sim --> B10["Ignora: idempotente"]
        B9 -- não --> B11["Consulta o provedor e aplica"]
    end

    subgraph reconc["Webhook perdido"]
        direction LR
        C1["Cliente na tela do PIX"] --> C2["Consulta o pagamento a cada 4 s"]
        C2 --> C3["Backend reconcilia com o provedor<br/>no máximo 1 vez a cada 10 s"]
        C4["PaymentRecoveryScheduler<br/>opcional, a cada 60 s"] --> C3
    end

    subgraph cozinha["Cozinha"]
        direction LR
        D1["Falha ao publicar no broker"] --> D2["Pedido continua gravado"]
        D2 --> D3["Ressincronização a cada 60 s"]
        D4["Queda do WebSocket"] --> D5["Reconexão com espera crescente"]
        D5 --> D6["Duas leituras da lista ao reconectar"]
    end

    cobranca ~~~ evento ~~~ reconc ~~~ cozinha
```

| Situação | Comportamento |
|---|---|
| Timeout ao criar a cobrança | A reserva fica em **quarentena**: o sistema não chama a OpenPix de novo, para nunca cobrar duas vezes. O cliente vê "Estamos confirmando o seu PIX". Resolução manual com o runner `p4-ops` (`SPRING_PROFILES_ACTIVE=p4-ops`), que só escreve com `--p4.confirm=ESCREVER` |
| Evento duplicado ou fora de ordem | Aplicado no máximo uma vez; um `PAID` tardio sobre um pagamento já encerrado vira anomalia para revisão |
| Backend fora do ar | A SQS tenta de novo; depois de 5 falhas o evento vai para a DLQ e dispara alarme. Corrigida a causa, o evento é reenviado da DLQ |
| Webhook nunca chega | O cliente com a tela aberta força a reconciliação; com `APP_PAYMENT_RECOVERY_ENABLED=true`, um agendador também reconcilia |
| OpenPix indisponível ou não configurada | O online aparece como indisponível e é recusado; o balcão continua funcionando |
| Backend acordando no Render | `WarmupGateFilter` responde `503` com `Retry-After`; os frontends avisam "o sistema está iniciando" e tentam de novo (3, 8 e 15 s) |
| MongoDB indisponível | Timeouts curtos e pool limitado: a requisição falha com erro tratado em vez de ficar presa |

Decisões registradas em [`docs/adr/`](docs/adr/): reserva antes da chamada ao provedor ([0008](docs/adr/0008-payment-reservation-before-provider-call.md)), criação de cobrança fechada por padrão ([0009](docs/adr/0009-online-payment-creation-fail-closed.md)), `409` como erro que deve ser tentado de novo ([0005](docs/adr/0005-409-is-retryable.md)) e `400`/`404` que não são descartados ([0007](docs/adr/0007-400-404-are-not-discarded.md)).

---

## Testes automatizados

Resultado do CI na `master`, commit [`b7d9a1d`](https://github.com/GuilhermeDoSantoss/pedacinhos-de-maria/commit/b7d9a1d), em 14/12/2026 ([execução](https://github.com/GuilhermeDoSantoss/pedacinhos-de-maria/actions/runs/49202290727)): **2.410 testes aprovados, nenhuma falha**.

| Suíte | Testes | O que é real | O que é simulado |
|---|---:|---|---|
| Backend Java (JUnit 5, Mockito, MockMvc, integração) | 1.615 | Spring, MongoDB 7 descartável, HTTP, STOMP | Provedores externos |
| Reserva de pagamento (`PaymentReservationMongoIT`) | 14 | MongoDB, índice único parcial e atualizações condicionais | — |
| Customer App | 187 | Módulos JavaScript | DOM (jsdom) e rede |
| Kitchen Dashboard | 250 | Módulos JavaScript | DOM e rede |
| Admin | 59 | Módulos JavaScript | DOM e rede |
| Landing Page | 27 | Módulos JavaScript | DOM |
| Imports e favicons dos frontends | 16 | Arquivos publicados | — |
| Lambda Webhook (Jest) | 84 | Código da Lambda, RSA-SHA256 | AWS |
| Lambda Consumer (Jest) | 81 | Código da Lambda, HMAC | AWS e backend |
| **E2E local** | **77** | **Jar do backend, MongoDB, SQS (ElasticMQ), as duas Lambdas, WebSocket e Chromium** | **OpenPix e Meta** |

O CI também roda um **smoke HTTP** do jar no perfil `prod` (health `UP`, online indisponível, cardápio `200`, cozinha sem token `401`) e valida a infraestrutura com `cfn-lint`, `sam build` e um smoke dos handlers empacotados.

O que o E2E local cobre ([`e2e/`](e2e/README.md)):

- **Balcão nas quatro formas:** gravado como `RECEIVED`, entregue à cozinha pelo STOMP em até 5 s, sem documento em `payments` e sem nenhuma chamada à OpenPix.
- **Online:** recusado com dinheiro, crédito ou débito; com PIX nasce `PENDING_PAYMENT`, fora da cozinha, com Copia e Cola sem URL.
- **Horário:** com o relógio simulado, 15:30 é aceito e 15:31, 10:59 e 23:59 são recusados; com o restaurante fechado, nada é gravado. A aplicação **não sobe** com o relógio simulado no perfil `prod` nem no Render.
- **Pagamento:** eventos duplicados, webhook sem assinatura ou adulterado, HMAC errado, replay, evento não confirmado pelo provedor, timeout na criação, DLQ e reenvio, reconciliação e quarentena.
- **Navegador:** pedido completo no celular, cozinha recebendo, preparando e marcando pronto, queda e volta do WebSocket, sessão vencida, backend acordando, pedido feito só com o teclado e verificação de acessibilidade com axe-core.
- **Logs:** auditoria de segredos e dados pessoais nos logs gerados durante a suíte.

> **Teste local não é homologação.** Nenhuma suíte automatizada cria cobrança real ou envia mensagem real. A homologação com OpenPix, AWS, Render e Meta é uma etapa manual descrita em [`docs/operations/FINALIZACAO-PROJETO.md`](docs/operations/FINALIZACAO-PROJETO.md).

---

## CI/CD e deploy

```mermaid
flowchart LR
    DEV["Branch de trabalho"] --> PR["Pull Request"]
    PR --> CI{"backend-tests.yml"}
    CI --> T1["suite-completa<br/>JUnit + MongoDB 7<br/>+ smoke HTTP prod"]
    CI --> T2["reservation-it<br/>MongoDB"]
    CI --> T3["frontends-e-lambdas<br/>4 frontends + 2 Lambdas"]
    CI --> T4["infra<br/>cfn-lint + sam build + smoke"]
    CI --> T5["e2e-local<br/>stack completa + Chromium"]
    PR -.->|mudança em payment| T6["p4-mongo-it.yml"]
    T1 & T2 & T3 & T4 & T5 --> REV["Revisão e aprovação<br/>do responsável"]
    REV --> MERGE["Merge na master"]
    MERGE --> CI2["CI de novo na master"]
    MERGE --> RENDER["Render publica o backend<br/>e os sites, se o Auto-Deploy<br/>estiver ligado"]
    RENDER --> SMOKE["Smoke pós-deploy<br/>verificar.mjs --ambiente prod"]
```

- **Nenhum workflow faz deploy.** O GitHub Actions só testa. A publicação é feita pelo Render a partir da `master`.
- **Backend:** Web Service Docker do Render, definido em [`render.yaml`](render.yaml), com health check em `/actuator/health`.
- **Frontends:** quatro Static Sites do Render, cada um publicado a partir da própria pasta. Cada `config.js` reconhece o domínio de produção, o de homologação e o `localhost`.
- **Homologação:** um Blueprint separado ([`infra/render/render.homologacao.yaml`](infra/render/render.homologacao.yaml)) cria backend e sites `-hml` com `autoDeploy: false`, banco próprio e cabeçalhos de segurança.
- **AWS:** a infraestrutura do webhook é publicada **à parte e manualmente** com `sam build` e `sam deploy` a partir de [`infra/template.yaml`](infra/template.yaml). O CI só valida o template.
- **Docker:** build em duas etapas (`maven:3.9-eclipse-temurin-21` → `eclipse-temurin:21-jre-alpine`), usuário sem privilégios e `HEALTHCHECK`.
- **Keep-alive:** o plano gratuito do Render hiberna o backend. Um workflow chama `/internal/keep-alive` a cada hora e outro cobre a janela de funcionamento do restaurante com intervalos curtos. O agendador do GitHub pode atrasar; por isso os frontends também tratam o backend acordando.

| Ambiente | Endereço |
|---|---|
| Landing Page | https://pedacinhos-de-maria.onrender.com/ |
| Customer App | https://pedacinho-customer.onrender.com/ |
| Kitchen Dashboard | https://pedacinho-dashboard.onrender.com/ |
| Admin | https://pedacinho-admin.onrender.com/ |
| Backend | https://pedacinho-de-maria.onrender.com/ |

---

## Tecnologias e versões

### Backend

| Tecnologia | Versão | Uso |
|---|---|---|
| Java | 21 | Linguagem |
| Spring Boot | 3.5.16 | Framework da aplicação |
| Spring Security | 6.5 (gerenciado pelo Boot) | Autenticação e autorização |
| Spring Data MongoDB | gerenciado pelo Boot | Persistência |
| Spring WebSocket + STOMP | gerenciado pelo Boot | Tempo real |
| Spring Validation e Actuator | gerenciados pelo Boot | Validação e health check |
| jjwt (`io.jsonwebtoken`) | 0.12.6 | JWT |
| springdoc-openapi | 2.8.17 | Documentação da API (desligada em produção) |
| MapStruct | 1.6.2 | Conversão entre entidades e DTOs |
| Lombok | 1.18.42 | Menos código repetitivo |
| Maven | wrapper incluído | Build |

### Frontends

| Tecnologia | Uso |
|---|---|
| HTML5 e CSS3 | Estrutura e estilo, sem framework de CSS |
| JavaScript (ES modules) | Toda a lógica, sem bundler e sem framework |
| Cliente STOMP próprio | WebSocket nativo do navegador |
| Fraunces e Inter | Tipografia da identidade visual |

### Integrações e infraestrutura

| Tecnologia | Uso |
|---|---|
| OpenPix | Cobranças PIX Copia e Cola e webhooks |
| AWS API Gateway, Lambda (Node.js 22, TypeScript), SQS e DLQ | Entrada e entrega dos eventos de pagamento |
| AWS SAM, CloudWatch e SNS | Infraestrutura como código, logs e alarmes |
| Meta WhatsApp Cloud API | Aviso de pedido pronto |
| MongoDB Atlas | Banco gerenciado |
| Docker | Imagem do backend |
| Render | Backend e quatro sites estáticos |
| GitHub Actions | CI e keep-alive |

### Testes

| Ferramenta | Uso |
|---|---|
| JUnit 5, Mockito, MockMvc | Backend |
| MongoDB 7 em contêiner | Integração |
| `node:test` e jsdom | Frontends |
| Jest e ts-jest | Lambdas |
| Playwright 1.63 e Chromium | E2E local em navegador |
| axe-core | Acessibilidade |
| ElasticMQ | SQS local no E2E |

---

## Estrutura do repositório

```text
pedacinhos-de-maria/
├── pom.xml, Dockerfile, docker-compose.yaml, render.yaml
├── src/
│   ├── main/java/com/pedacinhodemaria/
│   │   ├── config/        # segurança, WebSocket, índices, seeders, seleção do provedor, relógio
│   │   ├── modules/
│   │   │   ├── auth/      # contas, JWT, aprovação
│   │   │   ├── menu/      # cardápio
│   │   │   ├── order/     # pedidos, status, cronômetro, STOMP, WhatsApp
│   │   │   ├── payment/   # PIX, reserva, eventos, recuperação, runner p4-ops
│   │   │   └── health/    # keep-alive
│   │   └── shared/        # erros, ApiError, mascaramento de logs
│   ├── main/resources/    # application.yml, application-dev.yml, application-prod.yml
│   └── test/java/         # testes por módulo
├── pedacinho-frontend/
│   ├── landing-page/  customer-app/  kitchen-dashboard/  admin/
│   └── tests/         # testes da cozinha, do admin, da landing, imports e favicons
├── webhook-lambda/    # Lambda que valida o webhook da OpenPix e publica no SQS
├── consumer-lambda/   # Lambda que lê o SQS e chama o backend com HMAC
├── infra/             # template SAM e Blueprint de homologação do Render
├── e2e/               # E2E local multi-componente
├── scripts/           # homologação, infraestrutura, keep-alive, documentação
├── docs/              # ADRs, regras de negócio, operação, segurança, imagens do README
└── .github/workflows/ # backend-tests, p4-mongo-it, keep-alive
```

---

## Como rodar localmente

### Pré-requisitos

Java 21, Maven (ou o `./mvnw` incluído), Docker e Node.js 22 para os testes de frontend e o E2E.

### Backend

```bash
docker run -d --name pedacinho-mongo -p 27017:27017 mongo:7
```

```bash
export MONGODB_URI=mongodb://localhost:27017/pedacinho
export JWT_SECRET="$(openssl rand -hex 48)"
export PAYMENT_EVENTS_HMAC_SECRET="$(openssl rand -hex 48)"
export OWNER_EMAIL=dona@exemplo.test
export OWNER_PASSWORD='troque-esta-senha'
export CORS_ALLOWED_ORIGINS=http://localhost:5500,http://localhost:5501,http://localhost:5502
./mvnw spring-boot:run
```

Sem `PAYMENT_PROVIDER`, o pagamento online fica indisponível e o balcão funciona normalmente. Nos perfis `dev` e `prod`, `MealDataInitializer` cria alguns pratos iniciais se a coleção `meals` estiver vazia; acompanhamentos, extras e bebidas são cadastrados direto no banco.

### Frontends

Cada frontend é estático e precisa de um servidor HTTP (os módulos ES não funcionam por `file://`):

```bash
cd pedacinho-frontend/customer-app && python3 -m http.server 5500
```

```bash
cd pedacinho-frontend/kitchen-dashboard && python3 -m http.server 5501
```

```bash
cd pedacinho-frontend/admin && python3 -m http.server 5502
```

Em `localhost`, os frontends usam o backend em `http://localhost:8080`.

### Testes

```bash
./mvnw test
```

```bash
cd pedacinho-frontend/customer-app && npm ci && npm test
```

```bash
cd pedacinho-frontend && npm run test:kitchen && npm run test:admin && npm run test:landing
```

```bash
./mvnw -DskipTests package && cd e2e && npm ci && npm test
```

### Capturas de tela e vídeo do README

```bash
./mvnw -DskipTests package && node scripts/docs/demo/capturar-telas.mjs
```

```bash
node scripts/docs/demo/gravar-video.mjs
```

Os dois usam a mesma stack do E2E local (Docker, com OpenPix e Meta simuladas) e precisam do `ffmpeg` para montar o vídeo.

---

## Variáveis de ambiente

Nenhum valor real aparece neste repositório. A lista completa por ambiente está em [`docs/operations/FINALIZACAO-PROJETO.md`](docs/operations/FINALIZACAO-PROJETO.md).

| Variável | Obrigatória | Padrão | Uso |
|---|:---:|---|---|
| `MONGODB_URI` | sim | — | Conexão com o MongoDB |
| `JWT_SECRET` | sim | — | Assinatura dos JWT |
| `PAYMENT_EVENTS_HMAC_SECRET` | sim | — | HMAC entre a Lambda Consumer e o backend |
| `SPRING_PROFILES_ACTIVE` | não | `dev` | `prod` em produção |
| `PORT` | não | `8080` | Porta HTTP (o Render injeta) |
| `CORS_ALLOWED_ORIGINS` | não | `localhost` nas portas 5500, 5501 e 8081 | Origens permitidas para REST e WebSocket |
| `JWT_EXPIRATION_MS` | não | `3600000` (1 h) | Validade do JWT |
| `ORDER_RETENTION_DAYS` | não | `30` | TTL dos pedidos |
| `OWNER_EMAIL`, `OWNER_PASSWORD`, `OWNER_NAME` | não | — | Primeira conta `OWNER` |
| `PAYMENT_PROVIDER` | não | vazio | `openpix` para PIX online; vazio desliga o online |
| `APP_PAYMENT_ONLINE_CREATION_ENABLED` | não | `false` | Autoriza a criação de cobranças |
| `APP_OPENPIX_BASE_URL`, `APP_OPENPIX_APP_ID` | com OpenPix | — | API da OpenPix |
| `APP_PAYMENT_RECOVERY_ENABLED` | não | `false` | Agendador de reconciliação |
| `APP_WHATSAPP_ENABLED` | não | `false` | Liga o envio do aviso |
| `WHATSAPP_API_URL`, `WHATSAPP_PHONE_NUMBER_ID`, `WHATSAPP_ACCESS_TOKEN` | com WhatsApp | — | API da Meta |
| `APP_WHATSAPP_APP_SECRET`, `APP_WHATSAPP_WEBHOOK_VERIFY_TOKEN` | com WhatsApp | — | Webhook da Meta |
| `WHATSAPP_NOTIFICATION_RETENTION_ENABLED` | não | `false` | TTL dos registros de aviso |

**Lambdas:** `PAYMENT_EVENTS_QUEUE_URL` e `OPENPIX_WEBHOOK_PUBLIC_KEY` (Webhook); `SPRING_BASE_URL` e `CONSUMER_SPRING_HMAC_SECRET` (Consumer). São definidas pelos parâmetros do template SAM.

---

## Decisões de arquitetura e trade-offs

| Problema | Decisão | Trade-off | Resultado |
|---|---|---|---|
| Um restaurante com uma equipe pequena precisa de um sistema confiável e barato | **Monólito modular** em um único Spring Boot | Escala só como um todo; os módulos não são publicados separadamente | Um deploy, uma base de código, transações e consultas simples; os limites entre módulos ficam no código |
| A cozinha precisa ver o pedido no mesmo instante | **WebSocket/STOMP** em vez de consulta periódica | Conexão aberta exige reconexão e ressincronização | Ticket em menos de um segundo; o painel se recupera sozinho de quedas |
| Pedido com itens, preços, consentimento e status lidos juntos | **MongoDB**, com garantias por índices únicos e atualizações condicionais | Sem transações relacionais entre muitas tabelas; as invariantes precisam de índices bem pensados | Documento fiel ao pedido; idempotência e liberação única garantidas pelo banco |
| O pagamento no restaurante sempre funcionou e não pode parar | **Balcão não depende de pagamento online** | O sistema não sabe se o cliente pagou no balcão | Se a OpenPix ou a AWS falharem, o restaurante continua vendendo |
| Pedido pago online não pode ser preparado de graça | **Online só chega à cozinha com confirmação validada** | O cliente espera alguns segundos até a confirmação | Nenhum pedido online é preparado sem pagamento confirmado no provedor |
| Timeout na criação da cobrança deixa dúvida se o PIX foi criado | **Reserva antes do provedor e quarentena**, sem nova chamada automática | A dúvida exige ação manual (`p4-ops`) | O cliente nunca é cobrado duas vezes pelo mesmo pedido |
| Eventos de pagamento chegam repetidos e fora de ordem | **Idempotência por evento, transições permitidas e consulta ao provedor** | Mais consultas à OpenPix | O estado final reflete o provedor, não a ordem de chegada dos eventos |
| WebSocket pode perder um evento | **Duas leituras ao conectar e ressincronização a cada 60 s** | Algumas consultas extras por minuto | Nenhum pedido some do quadro por falha de rede ou do broker |
| Gateway financeiro fora do ar ou não configurado | **Fechado por padrão:** online indisponível, balcão normal; gateway simulado proibido em produção | O online fica indisponível até a homologação | Não existe "pagamento de mentira" em produção |
| Contas da equipe não podem ser criadas por qualquer pessoa | **Cadastro `PENDING` + aprovação da `OWNER`**; `OWNER` só pelo seeder | A proprietária precisa aprovar cada pessoa | Nenhum cadastro público dá acesso à cozinha |
| Cliente não deve precisar de conta | **Customer App sem login**; o código do pedido funciona como token de acesso ao status | Quem tem o código vê o status | Pedido em poucos toques; código aleatório e limite de assinaturas contra varredura |
| Fotos do cardápio | **Arquivos estáticos do próprio Customer App**; o banco guarda só o caminho | Trocar uma foto exige publicar o site | Sem custo de armazenamento externo (uma versão com S3 foi revertida) |

Mais detalhes nos ADRs em [`docs/adr/`](docs/adr/) e nos contratos entre componentes em [`docs/adr/contracts.md`](docs/adr/contracts.md).

---

## Desafios técnicos enfrentados

- **Fuso horário na validação de retirada.** O servidor roda em UTC e a regra é em horário de São Paulo; a comparação direta recusava horários válidos. A correção lê o relógio no fuso do restaurante. Para testar com o restaurante fechado, o E2E desloca só o relógio da política de retirada, e a aplicação se recusa a subir com esse ajuste em produção.
- **Carregamento infinito em produção.** Um `import` quebrado em um módulo ES fazia o Customer App nunca sair de "Carregando cardápio". Além da correção, um teste resolve todos os imports e arquivos referenciados pelos quatro frontends.
- **Pedido que sumia do quadro.** Um teste E2E intermitente mostrou que, se o pedido fosse liberado no instante em que a cozinha conectava, ele não aparecia. A causa era a leitura HTTP chegar antes da assinatura do WebSocket estar ativa; a solução foi uma segunda leitura de confirmação.
- **Cobrança duplicada em timeout.** O desenho da reserva antes da chamada ao provedor, com quarentena e um runner de operação, saiu da pergunta "o que acontece se a OpenPix demorar 30 s e o cliente tentar de novo?".
- **Cold start do Render.** O backend gratuito hiberna; o primeiro pedido do dia esperava a aplicação subir. O backend responde `503` com `Retry-After` durante o aquecimento, os frontends avisam e tentam de novo e um keep-alive cobre o horário de funcionamento.
- **`401` em vez de `403`.** O filtro anônimo padrão do Spring Security fazia uma requisição sem token parecer "sem permissão". Desligá-lo deu a resposta correta.
- **CORS aberto por engano.** Um curinga padrão sobrescrevia a lista configurada; hoje as origens vêm só de `CORS_ALLOWED_ORIGINS`.
- **Fluxo de aprovação reescrito.** A aprovação de contas por mensagem externa e token foi substituída pela aprovação dentro do Admin.
- **Credencial exposta no histórico do Git.** Uma credencial antiga do MongoDB foi encontrada no histórico; os arquivos atuais não têm segredos, e a rotação está documentada em [`docs/security/mongodb-atlas-credential-rotation.md`](docs/security/mongodb-atlas-credential-rotation.md).

---

## Estado atual e próximos passos

Versão do código: **`1.2.0-rc.1`** (release candidate, ver [`docs/operations/RELEASE-CANDIDATE.md`](docs/operations/RELEASE-CANDIDATE.md)).

- Notas de versão: [`docs/operations/RELEASE-NOTES-1.2.0-rc.1.md`](docs/operations/RELEASE-NOTES-1.2.0-rc.1.md).
- Homologação dos 18 cenários e parecer de go-live (hoje **NO-GO para o PIX online**, operação de balcão mantida): [`docs/operations/PARECER-HOMOLOGACAO-GO-LIVE.md`](docs/operations/PARECER-HOMOLOGACAO-GO-LIVE.md).

### Implementado e testado

Presente no código e aprovado no CI de 14/12/2026 (commit [`b7d9a1d`](https://github.com/GuilhermeDoSantoss/pedacinhos-de-maria/commit/b7d9a1d), [execução](https://github.com/GuilhermeDoSantoss/pedacinhos-de-maria/actions/runs/49202290727)):

- Cardápio, assistente de pedido, pedido no balcão nas quatro formas e acompanhamento em tempo real.
- Quadro da cozinha com WebSocket, ressincronização, cronômetro, preparo e pronto.
- Cadastro, aprovação de contas, JWT e autorização no WebSocket.
- Fluxo PIX Copia e Cola completo com provedor simulado: reserva, cobrança, webhook assinado, fila, HMAC, consulta ao provedor, liberação única, quarentena e reconciliação.
- Aviso por WhatsApp com consentimento, recusa e proteção contra duplicidade, com a API da Meta simulada.
- Infraestrutura AWS declarada e validada (`cfn-lint`, `sam build`).

### Publicado

- Os quatro sites e o backend estão no Render, com pedidos no balcão. O funcionamento em produção depois do último deploy foi confirmado pelo proprietário; a automação de testes deste repositório não acessa a produção.
- O PIX online está **desligado em produção** (`PAYMENT_PROVIDER` vazio).

### Pendente de homologação externa

| Integração | Situação |
|---|---|
| MongoDB Atlas | Rotação da credencial antiga e usuário com permissão mínima |
| OpenPix | Conta sandbox, AppID e chave pública do webhook |
| AWS | `sam deploy` do ambiente de homologação |
| Render | Ambiente de homologação a partir do Blueprint |
| Meta WhatsApp | Conta, número, modelo de mensagem aprovado e webhook |
| PIX real em produção | Só depois da homologação completa, com aprovação explícita |

O roteiro passo a passo, com validação e rollback de cada etapa, está em [`docs/operations/FINALIZACAO-PROJETO.md`](docs/operations/FINALIZACAO-PROJETO.md).

### Próximos passos técnicos

- [ ] Homologação real de OpenPix, AWS e Meta, seguida da ativação gradual do PIX em produção.
- [ ] HMAC v2 entre a Lambda e o backend, com deploy coordenado ([plano](docs/security/hmac-v2-migration-plan.md)).
- [ ] Migração para o Spring Boot 4.x (a linha 3.5 saiu do suporte gratuito em 06/2026).
- [ ] Atualizar o status do pedido no celular do cliente também a cada reconexão do WebSocket.
- [ ] Ajustar a hierarquia de títulos no cardápio e no Admin (aviso moderado de acessibilidade).

---

## Autor

**Guilherme dos Santos**
Engenheiro de software: Java, Spring Boot e arquitetura de software.

GitHub: [@GuilhermeDoSantoss](https://github.com/GuilhermeDoSantoss)

Projeto desenvolvido para o restaurante da família, a partir de um problema real de operação.
