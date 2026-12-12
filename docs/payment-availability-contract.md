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

## Criação e exibição (PIX Copia e Cola)

`POST /api/v1/orders/{code}/payment` devolve a cobrança com `copyPaste` (o código PIX) e `expiresAt`. `qrCode` e
`checkoutUrl` vêm nulos; o app ignora `checkoutUrl` e nunca redireciona.

1. O app mostra o código como texto, com o botão de copiar, só quando o status é `PENDING` e o código começa por
   `000201`, tem de 40 a 1.024 caracteres e nenhuma quebra de linha. Fora disso, avisa que o PIX está indisponível.
2. Não há formulário de e-mail, CPF, login ou cadastro, e nenhum dado do comprador é enviado ao provedor.
3. Ao criar a cobrança, o app guarda no aparelho apenas o código do pedido (3 horas de validade).
4. `GET /api/v1/orders/{code}/payment` devolve a cobrança ativa (404 quando não há). O app consulta a cada 4 s
   enquanto espera; repetir o `POST` devolve a cobrança existente, sem criar outra.

## Confirmação

- O navegador nunca confirma pagamento: copiar o código, o cronômetro e qualquer estado local são só informativos.
- A confirmação só abre quando o backend devolve `PAID` e o pedido saiu de `PENDING_PAYMENT` para um estado
  liberado (`RECEIVED`, `PREPARING`, `READY`, `DELIVERED`). Pagamento aprovado com pedido cancelado é tratado como
  caso para o atendente.
- Ao recarregar a página com um pedido guardado, o app só consulta: com cobrança, volta à tela do PIX; sem
  cobrança, oferece gerá-la por clique; pedido `CANCELLED` ou desconhecido, limpa a lembrança.

## Configuração (sem valores secretos)

| Propriedade | Padrão | Efeito |
|---|---|---|
| `app.payment.provider` | vazio | `openpix`, `fake` ou vazio. Vazio: nenhum provedor, PIX fechado. `mercadopago` é legado: só consulta e cancela cobranças antigas, nunca cria. Outro valor: a aplicação não sobe. |
| `app.payment.online.creation-enabled` | `false` | Autoriza criar cobranças novas, só com `openpix`. Com vazio, `fake` ou `mercadopago` a combinação é rejeitada. |
| `app.payment.simulation.allowed` | `false` | Autoriza o gateway simulado; exige perfil `dev` ou `test` e é recusada com `prod` ou `RENDER`. |
| `app.openpix.base-url` (`APP_OPENPIX_BASE_URL`) | vazio | Endereço https da API da OpenPix (sandbox ou produção). Sem ele o gateway não declara capacidade. |
| `app.openpix.app-id` (`APP_OPENPIX_APP_ID`) | vazio | AppID da conta, **segredo**: só em variável de ambiente, nunca no Git. Sem ele o gateway não declara capacidade. |
| `app.openpix.connect-timeout-ms` / `read-timeout-ms` | `5000` / `10000` | Timeouts das chamadas à OpenPix. |

Na Webhook Lambda: `OPENPIX_WEBHOOK_PUBLIC_KEY` (chave pública do webhook, do mesmo ambiente da conta).

Simulação local: `APP_PAYMENT_PROVIDER=fake`, `APP_PAYMENT_SIMULATION_ALLOWED=true`, `SPRING_PROFILES_ACTIVE=dev`.

## Homologação (pendente)

Nada abaixo foi executado. A OpenPix está aprovada só para desenvolvimento e sandbox.

1. Conta de sandbox da Woovi, com AppID e chave pública do webhook de TESTE. Nunca credenciais de produção.
2. Conferir no sandbox: criação sem `customer`; `return_existing` devolvendo a mesma cobrança; valor bruto na
   consulta; efeito do `DELETE` e a consulta seguinte; cobrança vencida; formato e assinatura reais do webhook.
3. Fluxo completo com cobrança simulada: código exibido no app, webhook recebido, consulta, pedido liberado para a
   cozinha.
4. Só então ligar `app.payment.online.creation-enabled=true`.
