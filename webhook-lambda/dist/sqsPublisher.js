"use strict";
Object.defineProperty(exports, "__esModule", { value: true });
exports.publishPaymentEvent = publishPaymentEvent;
const client_sqs_1 = require("@aws-sdk/client-sqs");
const sqsClient = new client_sqs_1.SQSClient({});
/**
 * MessageAttributes carrega eventType separado do body só para permitir
 * métricas/filtragem futura no CloudWatch sem precisar desserializar o
 * body inteiro — não é usado por nenhuma lógica de negócio, é só
 * observabilidade opcional.
 */
async function publishPaymentEvent(queueUrl, event) {
    await sqsClient.send(new client_sqs_1.SendMessageCommand({
        QueueUrl: queueUrl,
        MessageBody: JSON.stringify(event),
        MessageAttributes: {
            eventType: {
                DataType: "String",
                StringValue: event.eventType,
            },
        },
    }));
}
//# sourceMappingURL=sqsPublisher.js.map