# Regras de negócio de pagamento

Documento de referência das regras de pagamento do Pedacinhos de Maria: o que vale, onde o código garante e quais
testes comprovam. Qualquer mudança nessas regras exige atualizar este documento e os testes citados.

## 1. Resumo

| | **ONLINE** | **BALCÃO (`AT_COUNTER`)** |
|---|---|---|
| Formas aceitas | Somente **PIX Copia e Cola** | Dinheiro, PIX presencial, crédito e débito |
| Onde o cliente paga | No app do banco, com o código copiado no site | No restaurante |
| Redirecionamento | Nenhum (sem Checkout Pro, sem página externa; QR Code não é obrigatório) | Não se aplica |
| Status ao criar | `PENDING_PAYMENT` | `RECEIVED` |
| Quando chega à cozinha | Só depois da confirmação financeira validada | **Na hora**, pelo WebSocket |
| Integração financeira | Cobrança na OpenPix, webhook assinado, consulta ao provedor | **Nenhuma** (sem cobrança, webhook ou gateway) |
| Registro de pagamento | Documento em `payments` (`PENDING` → `PAID`) | Nenhum: o sistema guarda só a forma escolhida e **nunca marca como pago** |
| Sem provedor configurado | Recusado (409), nada é gravado | Funciona normalmente |

Pedido sem `paymentMode` (clientes antigos) é tratado como balcão.

## 2. Pagamento online: somente PIX Copia e Cola

1. O Customer App só oferece "Pagar agora com PIX" como opção online, e só quando o backend responde
   `onlineAvailable: true` em `GET /api/v1/payments/availability`.
2. `POST /api/v1/orders` com `paymentMode=ONLINE` e forma diferente de PIX é recusado com 400, antes de gravar.
3. O pedido nasce `PENDING_PAYMENT`. Ele não aparece em `GET /kitchen/orders`, não é publicado no WebSocket e a
   cozinha não consegue mudar o status dele.
4. `POST /api/v1/orders/{código}/payment` cria a cobrança na OpenPix (`correlationID = paymentId`, valor em centavos
   exatos) e devolve o `copyPaste`. A resposta não traz URL de checkout e o app nunca redireciona.
5. A confirmação chega por webhook da OpenPix → API Gateway → Lambda de webhook (assinatura RSA-SHA256 sobre o corpo
   bruto) → SQS → Lambda consumer (HMAC) → `POST /internal/payments/{paymentId}/events`.
6. O evento é só um gatilho: o backend **consulta a OpenPix** e confere referência, valor e moeda antes de marcar
   `PAID`. Evento não confirmado pelo provedor responde 409 e nunca libera o pedido.
7. Com `PAID`, o pedido passa a `RECEIVED` numa atualização atômica condicionada a `PENDING_PAYMENT` e é publicado
   **uma única vez** para a cozinha.
8. Garantias financeiras: idempotência por `providerEventId`; um pagamento ativo por pedido (índice único parcial);
   timeout ou erro na criação coloca a reserva em quarentena, sem segunda chamada ao provedor; reconciliação
   periódica cobre webhook perdido; gateway simulado é recusado no perfil `prod` e no Render.

## 3. Pagamento no balcão: direto para a cozinha

1. O cliente escolhe "Pagar no balcão", a forma (dinheiro, PIX, crédito ou débito) e confirma.
2. O backend valida o pedido como qualquer outro (cardápio ativo, valores calculados no servidor, telefone quando é
   para viagem, horário de funcionamento), grava com `status=RECEIVED`, `paymentMode=AT_COUNTER` e a forma escolhida.
3. O pedido é publicado **imediatamente** em `/topic/kitchen-orders`. Não há espera por webhook, cobrança online nem
   confirmação financeira.
4. O sistema não registra o pagamento presencial: nenhum documento em `payments`, `confirmedAt` vazio. Pedir uma
   cobrança online para um pedido de balcão é recusado.
5. Na cozinha, o ticket mostra **"Cobrar no balcão · <forma>"**. Pedido online mostra **"Pago online · PIX"**.
6. O aviso pelo WebSocket é de melhor esforço: se a publicação falhar, o pedido continua gravado, o cliente recebe a
   confirmação normalmente e a cozinha o recebe na ressincronização (ao reconectar e a cada 60 s).
7. A cada conexão, o painel da cozinha lê a lista de pedidos duas vezes: a segunda leitura cobre o pedido liberado no
   instante entre a primeira leitura e a assinatura do WebSocket ficar ativa. Vale também para o pedido online pago.

## 4. Horário de funcionamento

- Pedidos só são aceitos com retirada entre **11:00 e 15:30**, no fuso `America/Sao_Paulo`, e nunca no passado
  (`PickupTimePolicy`). Fora disso, 400 "Horário de retirada...", sem gravar nada. O cardápio continua visível.
- A regra vale para online e balcão, em produção, com o relógio do sistema.
- Para testar com o restaurante fechado, a suíte E2E usa `APP_ORDER_PICKUP_POLICY_START_AT`, que desloca **somente**
  o relógio da política de retirada. A aplicação **não sobe** com essa variável no perfil `prod` nem no Render
  (`ClockConfig`). Não existe rota de bypass.

## 5. Onde cada regra é garantida e testada

| Regra | Código | Testes |
|---|---|---|
| Online só PIX | `CreateOrderUseCase.resolvePaymentMode` | `CreateOrderUseCasePaymentModeTest.onlineRefusesEveryMethodThatIsNotPix`; E2E "ONLINE com ... é recusado" |
| Online indisponível sem provedor | `GatewayOnlinePaymentAvailability`, `PaymentProviderSelection` | `PaymentChargeCreatorOnlineAvailabilityTest`; E2E "SEM PROVEDOR" |
| Copia e Cola sem redirecionamento | `OpenPixPaymentGateway`, `pixPayment.js` | `OpenPixPaymentGatewayHttpTest`; `paymentFlow.test.mjs`; E2E "cobrança PIX" e "cliente no celular" |
| Só confirma com o provedor | `ProcessPaymentEventUseCase.verifyWithProvider` | `ProcessPaymentEventVerificationTest`; E2E "evento não verificado" e "HMAC válido mas..." |
| Liberação única para a cozinha | `ConfirmOrderPaymentUseCase` | `ConfirmOrderPaymentUseCaseTest`; E2E "eventos duplicados" |
| Sem cobrança dupla em timeout | `PaymentChargeCreator`, `PaymentCreationPolicy` | `PaymentChargeCreatorTest`; E2E "timeout na criação" |
| Assinatura do webhook e HMAC | Lambdas, `HmacSignatureVerifier` | Jest das Lambdas; E2E "webhook inválido", "HMAC incorreto", replay |
| Balcão nas 4 formas, direto à cozinha | `CreateOrderUseCase` | `everyCounterPaymentMethodGoesStraightToTheKitchen...`; E2E "BALCÃO em ..." (4) |
| Balcão sem integração financeira e sem "pago" | `CreateOrderUseCase`, `PaymentCreationPolicy` | E2E "BALCÃO em ..." (sem `payments`, sem chamada ao provedor, sem webhook) |
| Falha do WebSocket não perde o pedido | `OrderEventPublisher`, `CreateOrderUseCase.publishSafely`, `dashboard.js` (`startSafetySync`) | `OrderEventPublisherTest`; `aCounterOrderIsKept...WhenTheWebSocketPublishFails`; `dashboard.connection.test.mjs` 19–22 |
| Pedido liberado enquanto a cozinha conecta não some | `dashboard.js` (`syncAfterSubscribe`) | `dashboard.connection.test.mjs` 23–26; E2E "cozinha no desktop recebe o pedido pago" |
| Ticket "Pago online" × "Cobrar no balcão" | `orderRenderer.paymentBadge` | `paymentBadge.test.mjs`; E2E navegador |
| Horário aberto e fechado | `PickupTimePolicy`, `ClockConfig` | `PickupTimePolicyTest`; `ClockConfigTest`; E2E "HORÁRIO", "RESTAURANTE FECHADO", "PRODUÇÃO" |

Os testes E2E citados estão em `e2e/tests/` e rodam no CI (job `e2e-local`) com backend, MongoDB, SQS e WebSocket
reais e com a OpenPix e a Meta **simuladas**. Eles não substituem a homologação com os provedores reais
(`docs/operations/FINALIZACAO-PROJETO.md`).
