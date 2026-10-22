# ADR-0007 — 400/404 do Spring não descartam o evento; 2xx só vale com o contrato

## Contexto
A Consumer concluía a mensagem em 400/404 sem relançar e aceitava qualquer 2xx como sucesso (`result: "UNKNOWN"` com corpo incompatível). O único rastro do descarte eram os logs do Spring, que não são duráveis.

## Decisão
- 400 e 404 são **reentregues** (log `CONSUMER_EVENT_REJECTED`) e, esgotado `maxReceiveCount`, vão para a DLQ.
- Só um 2xx com o mesmo `paymentId` da URL e um `result` de `ApplyEventResult` (`APPLIED`, `DUPLICATE`, `IGNORED_OUT_OF_ORDER`, `ANOMALY`) conclui a mensagem. Outro 2xx vira falha retryable `invalid_response`.
- `paymentId` precisa casar `^[A-Za-z0-9_-]{1,64}$` e é codificado ao montar a URL.
- `ANOMALY` conclui a mensagem, mas gera WARN (`CONSUMER_EVENT_APPLIED ... result=ANOMALY`) para permitir alarme.

## Motivo
404 significa "o Spring não conhece este pagamento": pode ser corrida com a gravação do `Payment` (o gateway é chamado antes do `save`) ou pagamento órfão no provedor, que exige revisão humana. 400 indica bug de normalização. Descartar perde um evento financeiro; a DLQ o preserva. Reenviar é seguro porque o domínio é idempotente (ADR-0001).

## Consequências
Esses eventos gastam as 5 tentativas (~4 min) antes da DLQ. O ADR-0005 (409) segue válido.