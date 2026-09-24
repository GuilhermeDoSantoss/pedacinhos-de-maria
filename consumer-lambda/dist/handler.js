"use strict";
Object.defineProperty(exports, "__esModule", { value: true });
exports.handler = void 0;
const springClient_1 = require("./springClient");
const eventValidator_1 = require("./eventValidator");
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
 *
 * JSON malformado e contrato inválido (ver eventValidator.ts) TAMBÉM
 * relançam, mesmo sabendo que o retry vai falhar de forma idêntica em
 * toda tentativa: a alternativa (continue/engolir) removeria a mensagem
 * da fila sem nenhum rastro durável — diferente de 400/404, que já ficam
 * registrados nos logs do Spring antes de serem descartados aqui. Deixar
 * essas mensagens seguirem o mesmo caminho de retry limitado (maxReceiveCount)
 * até a DLQ é o que garante que um bug de normalização na Webhook Lambda,
 * ou uma mensagem corrompida, fique visível para investigação em vez de
 * desaparecer silenciosamente. O custo é só um atraso de alguns minutos
 * até a DLQ — aceitável no volume deste projeto, e mais simples do que
 * construir um caminho separado para pular direto para a DLQ.
 */
const handler = async (event) => {
    const springBaseUrl = process.env.SPRING_BASE_URL;
    const hmacSecret = process.env.CONSUMER_SPRING_HMAC_SECRET;
    if (!springBaseUrl || !hmacSecret) {
        throw new Error("CONSUMER_MISCONFIGURED missing_env_var");
    }
    for (const record of event.Records) {
        let rawParsed;
        try {
            rawParsed = JSON.parse(record.body);
        }
        catch {
            console.error(`CONSUMER_EVENT_MALFORMED_JSON messageId=${record.messageId}`);
            throw new Error(`JSON sintaticamente inválido na mensagem ${record.messageId} — encaminhando para DLQ após esgotar tentativas`);
        }
        let parsed;
        try {
            parsed = (0, eventValidator_1.validateNormalizedPaymentEvent)(rawParsed);
        }
        catch (err) {
            const reason = err instanceof eventValidator_1.InvalidEventContractError ? err.message : "erro desconhecido de validação";
            console.error(`CONSUMER_EVENT_INVALID_CONTRACT messageId=${record.messageId} reason=${reason}`);
            throw new Error(`Contrato inválido na mensagem ${record.messageId} — encaminhando para DLQ após esgotar tentativas`);
        }
        const { paymentId, ...body } = parsed;
        const outcome = await (0, springClient_1.sendPaymentEvent)(springBaseUrl, paymentId, body, hmacSecret);
        if (outcome.kind === "SUCCESS") {
            console.info(`CONSUMER_EVENT_APPLIED paymentId=${paymentId} providerEventId=${parsed.providerEventId} result=${outcome.result}`);
            continue;
        }
        if (outcome.kind === "PERMANENT_FAILURE") {
            console.error(`CONSUMER_EVENT_PERMANENT_FAILURE paymentId=${paymentId} providerEventId=${parsed.providerEventId} status=${outcome.status}`);
            continue; // não relança — reentrega não resolveria um 400/404 (ver matriz de retry aprovada); já registrado nos logs do Spring
        }
        if (outcome.reason === "hmac_rejected") {
            // Retryable por decisão do contrato aprovado (ver springClient.ts):
            // a única causa realmente transitória de 401 é a latência de rede
            // atrasar a chegada do request para além da janela de 60s — como
            // cada tentativa gera timestamp e assinatura novos, um retry
            // genuinamente pode corrigir esse caso específico. Um secret
            // divergente entre Consumer e Spring é determinístico (todo retry
            // falha igual) e termina na DLQ do mesmo jeito após maxReceiveCount
            // — mas o alerta abaixo já dispara em CADA tentativa, então a
            // detecção não fica atrasada esperando a DLQ.
            console.error(`CONSUMER_SECURITY_ALERT reason=hmac_rejected paymentId=${paymentId}`);
        }
        console.warn(`CONSUMER_EVENT_RETRYABLE_FAILURE paymentId=${paymentId} providerEventId=${parsed.providerEventId} reason=${outcome.reason ?? outcome.status}`);
        throw new Error(`Falha transitória ao processar evento ${parsed.providerEventId} — reentrega via SQS`);
    }
};
exports.handler = handler;
//# sourceMappingURL=handler.js.map