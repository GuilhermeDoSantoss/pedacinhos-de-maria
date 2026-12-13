# ADR 0008 — Reserva de pagamento antes da chamada ao provedor

> **Situação (dez/2026):** em vigor. O provedor passou a ser a OpenPix (ADR-0010); a chave de idempotência é o `correlationID`, igual ao `paymentId`.

## Contexto
A criação da cobrança chamava o Mercado Pago antes de qualquer registro local, com um `paymentId` novo a cada
chamada (que também é a `X-Idempotency-Key`). Um timeout ou uma queda depois do provedor aceitar a requisição
perdia o identificador da cobrança, e a repetição gerava outra chave e, portanto, outra cobrança pagável.
Duas requisições concorrentes também chamavam o provedor duas vezes antes de o índice único agir.

## Decisão
1. A tentativa nasce `CREATED` e persistida, com `paymentId` e valor congelados, antes da chamada externa. O
   índice único parcial `order_code_active_unique` (CREATED/PENDING) mantém uma tentativa ativa por pedido.
2. Quem chama o provedor antes reivindica a reserva por `findAndModify` atômico (token + lease). A conclusão
   (`CREATED → PENDING`) só vale para o token que detém a posse; uma execução superada nunca sobrescreve.
3. A chave de idempotência é sempre o `paymentId` da reserva e o valor enviado é sempre o da reserva.
4. **Replay desligado por padrão.** A retenção da chave de idempotência do PIX online não está comprovada;
   repetir uma chave expirada cria outra cobrança. `app.payment.creation.replay-window` (padrão `PT0S`) só deve
   ser ligado com um prazo menor ou igual ao comprovado. Sem replay, o provedor é chamado uma única vez por reserva.
5. Resultado desconhecido (timeout, 5xx, 4xx ambíguo, resposta ilegível) mantém a reserva em `CREATED`. Nunca se
   libera nova tentativa por timeout, passagem de tempo ou ausência de `providerTransactionId`. Só saem da
   quarentena: adoção de uma cobrança que o provedor confirma (referência, valor, moeda e id) ou encerramento manual
   com referência de evidência (`ResolveAmbiguousReservationUseCase`).
6. Cancelar não neutraliza. Uma cobrança de execução superada é gravada como `OrphanCharge` antes de qualquer
   cancelamento; só um estado final não aprovado, confirmado pelo provedor, a encerra. Cancelamento não confirmado,
   cobrança ainda pagável ou aprovada marcam `interventionReason` e bloqueiam nova cobrança para o pedido.
7. Eventos que chegam para uma reserva sem `providerTransactionId` viram 409 (`PaymentVerificationException`) e
   são reentregues, nunca aplicados.
8. O documento `Payment` passa a ter mais de um tipo de escritor; por isso todo replace confere `revision`.

9. **Política de liberação do pedido.** O pedido é liberado só pela cobrança principal PAID, verificada pelo provedor
   e sem `reviewRequired`. `blocksNewAttempt()` (cobrança extra aberta, `interventionReason`, `needsHumanReview()`)
   governa apenas a abertura de nova cobrança e nunca segura um pedido já pago. Cobrança extra aprovada com a
   principal não paga não libera o pedido: decisão humana.
10. **Revisão humana derivada de fatos gravados.** `needsHumanReview()` = (mais de uma execução chamou o provedor
    ou uma execução ficou sem contabilizar) e sem revisão registrada; não depende de nenhuma gravação posterior.
11. **Manutenção.** `PaymentOperationsRunner` (perfil `p4-ops`) desliga `MongoIndexInitializer` e `LoginWarmupRunner`
    e exige `--p4.confirm=ESCREVER` nas ações que escrevem.

## Consequências
- Uma falha transitória do provedor deixa o pedido em quarentena até haver evidência: é o custo deliberado de
  nunca arriscar cobrança em duplicidade. Habilitar o replay reduz esse custo e só deve ocorrer com a retenção comprovada.
- `createdAt` é o instante da reserva; `readyAt` é o da cobrança pronta e é de onde contam os 5 minutos do cliente.
  A resposta da API continua devolvendo `readyAt` em `createdAt`.
- Os casos de uso de resolução não têm endpoint HTTP no P4.
