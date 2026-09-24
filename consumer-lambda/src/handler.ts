import type { SQSEvent, SQSHandler } from "aws-lambda";
import { sendPaymentEvent } from "./springClient";
import { NormalizedPaymentEvent } from "./types";

/**
 * Batch size da fila é 1 (ver ADR-0006) — este loop sempre processa
 * exatamente um registro, mas percorre o array por segurança, sem assumir
 * a configuração da fila como invariante rígida deste código.
 *
 * Lançar (throw) faz o runtime da Lambda tratar a mensagem como não
 * processada — ela volta para a fila após o visibility timeout, sem
 * nenhuma chamada manual de delete/nack necessária (SQS event source
 * mapping padrão, sem partial batch response — desnecessário com batch
 * size 1).
 */
export const handler: SQSHandler = async (event: SQSEvent) => {
  const springBaseUrl = process.env.SPRING_BASE_URL;
  const hmacSecret = process.env.CONSUMER_SPRING_HMAC_SECRET;

  if (!springBaseUrl || !hmacSecret) {
    throw new Error("CONSUMER_MISCONFIGURED missing_env_var");
  }

  for (const record of event.Records) {
    let parsed: NormalizedPaymentEvent;
    try {
      parsed = JSON.parse(record.body) as NormalizedPaymentEvent;
    } catch {
      // Não deveria acontecer — a Webhook Lambda só publica payloads já
      // validados. Se acontecer mesmo assim, nenhum retry corrige um JSON
      // malformado: loga e segue sem relançar, para não gerar retries
      // inúteis até a DLQ.
      console.error(`CONSUMER_EVENT_MALFORMED_BODY messageId=${record.messageId}`);
      continue;
    }

    const { paymentId, ...body } = parsed;

    const outcome = await sendPaymentEvent(springBaseUrl, paymentId, body, hmacSecret);

    if (outcome.kind === "SUCCESS") {
      console.info(
        `CONSUMER_EVENT_APPLIED paymentId=${paymentId} providerEventId=${parsed.providerEventId} result=${outcome.result}`
      );
      continue;
    }

    if (outcome.kind === "PERMANENT_FAILURE") {
      console.error(
        `CONSUMER_EVENT_PERMANENT_FAILURE paymentId=${paymentId} providerEventId=${parsed.providerEventId} status=${outcome.status}`
      );
      continue; // não relança — reentrega não resolveria um 400/404 (ver matriz de retry aprovada)
    }

    if (outcome.reason === "hmac_rejected") {
      // Nunca deveria acontecer em operação normal — ver ADR-0004. Log
      // dedicado e de alta severidade para permitir alarme, sem esconder
      // isso dentro do log genérico de falha transitória abaixo.
      console.error(`CONSUMER_SECURITY_ALERT reason=hmac_rejected paymentId=${paymentId}`);
    }

    console.warn(
      `CONSUMER_EVENT_RETRYABLE_FAILURE paymentId=${paymentId} providerEventId=${parsed.providerEventId} reason=${
        outcome.reason ?? outcome.status
      }`
    );
    throw new Error(`Falha transitória ao processar evento ${parsed.providerEventId} — reentrega via SQS`);
  }
};