# ADR 0009 — Criação de cobranças online fechada por padrão, separada da reconciliação

> **Situação (dez/2026):** itens 1 a 4 em vigor. Os itens 5 (Checkout Pro) e 6 (timeouts do Mercado Pago) valem só para a consulta de cobranças antigas: pelo **ADR-0010**, quem cria cobranças é a OpenPix, com PIX Copia e Cola na própria página, e o Mercado Pago não cria mais nenhuma.

## Contexto

O gateway simulado era ativado por padrão quando `app.payment.provider` não existia, e o PIX transparente do
Mercado Pago exigia `payer.email`, dado que o fluxo do restaurante não coleta. Anunciar ou criar cobranças nessas
condições mostraria ao cliente um PIX que ninguém concilia, ou deixaria reservas presas sem cobrança.

## Decisão

1. **Três conceitos separados.**
   - *Provedor selecionado* (`app.payment.provider`): define quem responde por consulta, cancelamento e
     reconciliação de cobranças existentes.
   - *Capacidade* (`ChargeCreationReadiness`): o gateway declara se as pré-condições do provedor estão atendidas
     pelo fluxo da aplicação. É um contrato à parte de `PaymentGateway`.
   - *Autorização de criação* (`app.payment.online.creation-enabled`, padrão `false`): decisão do operador de
     vender PIX. A simulação autorizada em desenvolvimento ou teste já é, por si, essa autorização.
2. **Disponibilidade** (`OnlinePaymentAvailability`) = autorização E capacidade. Governa só a criação:
   `PaymentChargeCreator.createNew` e `resume` (o único ponto que chama o provedor para criar) recusam antes de
   reserva, posse ou chamada externa. Consulta, cancelamento e reconciliação não passam por essa regra.
3. **Seleção fail-fast** (`PaymentProviderSelection`): provedor desconhecido, simulação sem autorização explícita,
   simulação fora de perfil `dev` ou `test`, simulação com `prod` ou `RENDER`, provedor real combinado com
   simulação e autorização de criação sem provedor real derrubam a inicialização. Sem provedor, o
   `UnavailablePaymentGateway` mantém a aplicação de pé com o pagamento online fechado.
4. **Valor cobrável**: total ausente, não positivo ou com mais de duas casas nunca vira reserva nem é enviado ao
   provedor, na criação ou ao retomar uma reserva já gravada.
5. **Checkout Pro via Orders API** (`type=online`, `processing_mode=manual`) no lugar do PIX transparente:
   - O objeto `payer` é omitido por inteiro. Pela referência de criação, `payer` é opcional e só passa a exigir
     `payer.email` quando enviado. Nenhum dado pessoal sai do sistema.
   - O cliente é redirecionado ao `checkout_url` e conclui o pagamento no Mercado Pago. A resposta de criação só é
     aceita com `checkout_url` https de domínio do Mercado Pago, `external_reference` igual ao `paymentId`,
     `total_amount` igual ao pedido, moeda BRL (quando informada) e validade legível.
   - `config.payment_method.not_allowed_types` exclui os tipos que não são PIX. O padrão são os cinco tipos
     documentados que a configuração sempre precisa excluir (`credit_card`, `debit_card`, `ticket`,
     `account_money` e `wallet`; carteiras digitais usam `wallet`, e `digital_wallet` não é válido). Faltando algum,
     com formato inválido, com `bank_transfer`/`pix` na lista ou sem lista, o gateway não declara capacidade e a
     criação nunca chega ao provedor. `bank_transfer` é uma categoria, não sinônimo de PIX: outros ids da
     categoria, se existirem na conta, são excluídos por `not_allowed_ids` (que nunca pode conter `pix`). Que a
     exclusão realmente valha é uma verificação de Sandbox, e por isso a aprovação não depende dela.
   - A consulta só devolve aprovação com todas as evidências juntas: moeda BRL na order; transação
     `processed/accredited` com `payment_method.id=pix` (e tipo `bank_transfer` quando informado); e prova do valor
     pago. A prova pode vir de `paid_amount` (transação) e/ou `total_paid_amount` (order), campos que a referência
     de consulta documenta: ao menos um precisa vir e todos os que vierem precisam ser iguais ao valor da order.
     Ausente, vazio, ilegível ou divergente não prova nada. A order devolvida também precisa ser a consultada.
     Aprovada por outro meio, em outra moeda ou sem prova do valor nunca confirma o pedido: fica pendente e exige
     conferência humana.
   - Confirmação continua exclusiva do Spring: webhook é dica, a consulta ao provedor decide, valor e moeda BRL
     explícitos e iguais aos da reserva. Na criação, a moeda ausente é tolerada e outra moeda é recusada: criar o
     checkout não confirma dinheiro, e o valor e a referência da order criada são conferidos; já na confirmação a
     moeda precisa vir e ser BRL, tanto no adapter quanto no caso de uso.
6. **Timeouts**: as chamadas ao Mercado Pago usam fábrica de requisições com timeout de conexão e de leitura
   (`app.mercadopago.connect-timeout-ms`, `app.mercadopago.read-timeout-ms`); antes, o cliente configurado com
   timeouts nunca era injetado no gateway.

## Consequências

- Para encerrar a venda de PIX sem perder a reconciliação: manter o provedor e desligar
  `app.payment.online.creation-enabled`. Remover o provedor deixa as cobranças existentes sem quem consulte: o
  estado local não muda, eventos de pagamento falham de forma recuperável e são reprocessados quando houver
  provedor.
- O pagamento online só abre com a URL de retorno https configurada e a lista de tipos excluídos coerente.
- Em order cancelada ou vencida no provedor, o estado é `canceled` (a API não distingue expiração); a aplicação
  trata como cancelada, igualmente terminal e sem liberar o pedido.
- Não validado: se o checkout pede e-mail ou login ao comprador, se os outros meios realmente somem, se o PIX conclui
  e o formato da notificação de order do Checkout Pro. A homologação em Sandbox e um teste controlado são externos
  a este código e nunca são presumidos.
