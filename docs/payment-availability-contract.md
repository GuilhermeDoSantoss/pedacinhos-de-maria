# Pagamento online — contrato para o Customer App

Este documento descreve o que o backend oferece e o que o Customer App precisa respeitar. O PIX online só é
oferecido depois de homologado; hoje a criação de cobranças está fechada por padrão.

## Disponibilidade

`GET /api/v1/payments/availability` — público, somente leitura, sem efeito colateral.

- Resposta `200 OK`, `Cache-Control: no-store`: `{ "onlineAvailable": true }`. Nada além disso é devolvido.
- Consultar ao abrir a escolha de pagamento, a cada vez, sem guardar em `localStorage` nem em cache.
- `false`, erro de rede, status diferente de 200 ou JSON inesperado: tratar como indisponível, ocultar ou desabilitar
  o PIX e manter o pagamento presencial.
- A disponibilidade pode mudar entre a consulta e a criação. O backend recusa com `409 Conflict` e a mensagem
  "O pagamento online está indisponível no momento. Procure o atendimento do restaurante."; o app a exibe.
- O backend ainda aceita criar um pedido ONLINE com o PIX fechado (a recusa ocorre só ao criar a cobrança), e esse
  pedido fica em `PENDING_PAYMENT` e nunca chega à cozinha. O app deve consultar a disponibilidade antes de
  oferecer o PIX; esse consumo ainda não está implementado.

## Criação e redirecionamento (Checkout Pro)

`POST /api/v1/orders/{code}/payment` devolve a cobrança com `checkoutUrl` (e `copyPaste`/`qrCode` nulos).

1. O app só redireciona a um `checkoutUrl` https de domínio `mercadopago.com.br` ou `mercadopago.com`, sem
   credenciais embutidas e sem porta fora do padrão; qualquer outro valor é recusado.
2. Antes de redirecionar, o app guarda no aparelho apenas o código do pedido (3 horas de validade).
3. Não há formulário de e-mail no restaurante. O Mercado Pago, no seu ambiente, pode pedir dados ao comprador:
   isso ainda não foi verificado (ver homologação).
4. O mesmo endpoint, consultado por `GET /api/v1/orders/{code}/payment`, devolve o `checkoutUrl` da cobrança
   ativa, para o cliente voltar ao pagamento.

## Retorno do checkout

O backend envia a mesma URL de retorno para sucesso, pendente e falha (`app.mercadopago.checkout.return-url`,
https, a página do Customer App) com retorno automático. O Mercado Pago acrescenta parâmetros à URL.

- Voltar do checkout, a página de sucesso e os parâmetros da URL **não confirmam** o pagamento: o app descarta os
  parâmetros e só consulta o backend.
- Ao carregar a página com um pedido guardado, o app consulta o pedido: sem pagamento, volta à tela de pagamento
  sem criar cobrança; com o pedido liberado (`RECEIVED`, `PREPARING`, `READY`, `DELIVERED`), abre a confirmação;
  `CANCELLED` ou desconhecido, limpa a lembrança.
- A confirmação só abre quando o pedido saiu de `PENDING_PAYMENT` para um estado liberado. Pagamento aprovado com
  pedido cancelado é tratado como caso para o atendente.

## Configuração (sem valores secretos)

| Propriedade | Padrão | Efeito |
|---|---|---|
| `app.payment.provider` | vazio | `mercadopago`, `fake` ou vazio. Vazio: nenhum provedor, PIX fechado. Outro valor: a aplicação não sobe. |
| `app.payment.online.creation-enabled` | `false` | Autoriza criar cobranças novas com o provedor real. Com vazio ou `fake` a combinação é rejeitada. |
| `app.payment.simulation.allowed` | `false` | Autoriza o gateway simulado; exige perfil `dev` ou `test` e é recusada com `prod` ou `RENDER`. |
| `app.mercadopago.checkout.return-url` | vazio | URL https para onde o comprador volta. Sem ela o gateway não declara capacidade. |
| `app.mercadopago.checkout.not-allowed-types` | `credit_card,debit_card,ticket,account_money,wallet` | Tipos excluídos do checkout. Os cinco são obrigatórios (faltando algum, o gateway não declara capacidade); `digital_wallet` não é um valor válido (carteiras digitais usam `wallet`); `bank_transfer` e `pix` nunca podem constar. Outros tipos da conta entram aqui depois da conferência no Sandbox. |
| `app.mercadopago.checkout.not-allowed-ids` | vazio | Ids de meios a excluir (por exemplo, outro método de `bank_transfer` além do `pix`). Nunca pode conter `pix`. Só vai ao provedor quando preenchido. |
| `app.mercadopago.connect-timeout-ms` / `read-timeout-ms` | `5000` / `10000` | Timeouts das chamadas ao Mercado Pago. |

Simulação local: `APP_PAYMENT_PROVIDER=fake`, `APP_PAYMENT_SIMULATION_ALLOWED=true`, `SPRING_PROFILES_ACTIVE=dev`.

## Homologação (pendente)

Nada abaixo foi executado. O teste `MercadoPagoCheckoutProSandboxIT` está pronto, mas inerte.

1. Credenciais de TESTE e uma URL de retorno https. Nunca credenciais de produção.
2. Executar o teste de Sandbox (variáveis descritas no próprio arquivo). Ele cria orders sem `payer`, repete a
   criação com a mesma chave, tenta a mesma chave com outro valor, consulta, cancela, lista os meios de pagamento da
   conta e grava `target/mp-checkout-pro-contract-report.json`.
3. Conferir no relatório: criação aceita sem `payer`; `paymentTypes.onlyBankTransferRemains=true` (se for `false`, a
   lista de tipos excluídos precisa ser ajustada); `paymentTypes.bankTransferIdsOtherThanPix` vazio (se houver ids,
   conferir no checkout e usar `not-allowed-ids`); `currency` presente na consulta; mesma chave com o mesmo corpo
   devolve a mesma order; mesma chave com outro corpo é recusada; cancelamento aceito.
4. Com um comprador de TESTE, no navegador (o relatório traz o `manualChecklist`): anotar se o Mercado Pago pede
   e-mail ou login, quais meios aparecem, se o PIX de teste conclui, o `payment_method` e o valor pago finais, o
   retorno ao Customer App e a notificação recebida pelo webhook. Se o checkout exigir e-mail, ou se outros meios
   continuarem disponíveis, isso é uma limitação do contrato a registrar, não algo a contornar.
5. O normalizador do webhook aceita `type=order` com `data.id`, `external_reference`, `status` e `status_detail`; a
   notificação real do Checkout Pro precisa ser comparada com esse formato. O pipeline AWS não foi alterado.
6. Só então ligar `app.payment.online.creation-enabled=true`, com a URL de retorno configurada.
