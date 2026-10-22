"use strict";
Object.defineProperty(exports, "__esModule", { value: true });
exports.handler = void 0;
const springClient_1 = require("./springClient");
const eventValidator_1 = require("./eventValidator");
/**
 * Batch size da fila é 1 (ADR-0006): o loop percorre o array por segurança, mas qualquer
 * falha relança. O runtime devolve a mensagem à fila após o visibility timeout e, esgotado
 * maxReceiveCount, ela vai para a DLQ. Não há resposta parcial de batch — só seria
 * necessária se o batch size aumentasse.
 *
 * Nenhum evento é descartado por erro: JSON malformado, contrato inválido, HTTP 400/404 do
 * Spring (ADR-0007), 2xx fora do contrato e falhas transitórias relançam, para a DLQ
 * preservar o evento financeiro. Só um 2xx válido do Spring conclui a mensagem.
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
            // ANOMALY: pagamento confirmado numa tentativa já encerrada; o Spring marca reviewRequired,
            // aqui só garantimos um log em WARN que permita alarme.
            const log = outcome.result === "ANOMALY" ? console.warn : console.info;
            log(`CONSUMER_EVENT_APPLIED paymentId=${paymentId} providerEventId=${parsed.providerEventId} result=${outcome.result}`);
            continue;
        }
        if (outcome.kind === "REJECTED") {
            console.error(`CONSUMER_EVENT_REJECTED paymentId=${paymentId} providerEventId=${parsed.providerEventId} status=${outcome.status}`);
            throw new Error(`Evento ${parsed.providerEventId} rejeitado pelo Spring (HTTP ${outcome.status}) — reentrega via SQS até a DLQ`);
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