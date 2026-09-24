import { SQSClient, SendMessageCommand } from "@aws-sdk/client-sqs";
import { NormalizedPaymentEvent } from "./types";

const sqsClient = new SQSClient({});

/**
 * MessageAttributes carrega eventType separado do body só para permitir
 * métricas/filtragem futura no CloudWatch sem precisar desserializar o
 * body inteiro — não é usado por nenhuma lógica de negócio, é só
 * observabilidade opcional.
 */
export async function publishPaymentEvent(queueUrl: string, event: NormalizedPaymentEvent): Promise<void> {
  await sqsClient.send(
    new SendMessageCommand({
      QueueUrl: queueUrl,
      MessageBody: JSON.stringify(event),
      MessageAttributes: {
        eventType: {
          DataType: "String",
          StringValue: event.eventType,
        },
      },
    })
  );
}