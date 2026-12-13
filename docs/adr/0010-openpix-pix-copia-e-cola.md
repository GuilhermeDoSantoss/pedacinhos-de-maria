# ADR-0010 — OpenPix/Woovi como único provedor de cobranças novas; Checkout Pro só para consulta

## Contexto
O pagamento online do restaurante precisa ser PIX Copia e Cola na própria página, sem redirecionamento e sem pedir
e-mail, CPF, login ou cadastro. O Checkout Pro do Mercado Pago (ADR-0009, item 5) redirecionava o cliente, e o PIX
transparente do mesmo provedor exige `payer.email`.

## Decisão
- `OpenPixPaymentGateway` é o único provedor que cria cobranças (`app.payment.provider=openpix`).
- `mercadopago` virou provedor **legado**: o adapter fica só para consultar, cancelar e reconciliar cobranças
  antigas. Combiná-lo com `app.payment.online.creation-enabled=true` impede a inicialização, então ele nunca cria
  cobrança nova nem redireciona ninguém. A ferramenta e o teste de sandbox do Checkout Pro foram removidos.
  O código de criação do Checkout Pro também foi removido do adapter (requisição, URL de retorno, tipos
  excluídos): `createPayment` recusa sempre, sem chamada HTTP, e `canCreateCharges` é sempre falso. O adapter
  inteiro pode ser apagado quando for confirmado que não há cobrança do Mercado Pago pendente no banco.
- Fluxo: Customer App → Spring Boot → OpenPix → webhook-lambda → SQS → consumer-lambda → Spring Boot →
  confirmação financeira → cozinha (contratos em `contracts.md`).
- O webhook sozinho nunca confirma pagamento: ele só dispara a consulta autenticada do Spring à OpenPix, que
  confere referência, valor integral e estado da cobrança.
- Continuam valendo sem mudança: reserva antes da chamada (ADR-0008), criação fechada por padrão (ADR-0009, itens
  1 a 4), fila e reentrega (ADR-0001, 0005 a 0007), regra financeira só no Spring (ADR-0003).

## Consequências
- Não há roteamento de cobranças por provedor: só o gateway selecionado consulta. Com `openpix` ativo, um
  `Payment` gravado pelo Mercado Pago continua legível, mas não é encontrado na OpenPix e não muda de estado; para
  reconciliá-lo é preciso subir a aplicação com `mercadopago` (criação fechada).
- O adapter legado só pode ser apagado depois de confirmado, no banco e na conta do Mercado Pago, que não existe
  cobrança dele pendente ou paga sem conciliação.
- O campo `checkoutUrl` permanece em `Payment` (`checkout_url`) e em `PaymentResponse`, sempre nulo para a
  OpenPix; a remoção depende de análise dos dados gravados.
- Produção depende da homologação em sandbox, ainda não feita: efeito do `DELETE`, `return_existing` em cobrança
  encerrada, formato real do webhook.
