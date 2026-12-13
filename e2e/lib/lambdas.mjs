/**
 * Executa as Lambdas REAIS (código compilado de webhook-lambda/ e consumer-lambda/) fora da AWS.
 *
 * - WebhookGateway: servidor HTTP que traduz cada requisição no evento do API Gateway HTTP API (payload v2.0) e chama
 *   o handler da Lambda de webhook. A Lambda publica na fila do ElasticMQ pelo AWS SDK (AWS_ENDPOINT_URL_SQS).
 * - SqsConsumerPoller: imita o event source mapping do SQS com BatchSize 1: recebe uma mensagem, chama o handler da
 *   Lambda consumer e só apaga a mensagem se o handler terminar sem erro. Em erro, a mensagem volta a ficar visível
 *   depois do visibility timeout e, ao passar de maxReceiveCount, o próprio ElasticMQ a move para a DLQ.
 */
import http from 'node:http';
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';
import { ReceiveMessageCommand, DeleteMessageCommand } from '@aws-sdk/client-sqs';

const require = createRequire(import.meta.url);
const repoRoot = fileURLToPath(new URL('../../', import.meta.url));

export function loadHandler(lambdaDir) {
    return require(`${repoRoot}${lambdaDir}/dist/handler.js`).handler;
}

export class WebhookGateway {
    constructor({ handler }) {
        this.handler = handler;
        this.responses = [];
    }

    async start(port) {
        this.server = http.createServer(async (req, res) => {
            const chunks = [];
            for await (const chunk of req) chunks.push(chunk);
            const body = Buffer.concat(chunks).toString('utf8');
            const url = new URL(req.url, 'http://x');
            const headers = Object.fromEntries(Object.entries(req.headers).map(([k, v]) => [k.toLowerCase(), String(v)]));
            const event = {
                version: '2.0',
                routeKey: `${req.method} ${url.pathname}`,
                rawPath: url.pathname,
                rawQueryString: url.search.slice(1),
                headers,
                body,
                isBase64Encoded: false,
                requestContext: { http: { method: req.method, path: url.pathname, sourceIp: '127.0.0.1' }, requestId: `e2e-${Date.now()}` },
            };
            let result;
            if (req.method !== 'POST' || url.pathname !== '/webhooks/openpix') {
                result = { statusCode: 404, body: 'Not Found' }; // o API Gateway só roteia POST /webhooks/openpix
            } else {
                try {
                    result = await this.handler(event);
                } catch {
                    result = { statusCode: 500, body: 'Internal Server Error' };
                }
            }
            this.responses.push(result.statusCode);
            res.writeHead(result.statusCode, { 'content-type': 'text/plain' });
            res.end(result.body ?? '');
        });
        await new Promise((resolve) => this.server.listen(port, '127.0.0.1', resolve));
        this.url = `http://127.0.0.1:${port}/webhooks/openpix`;
        return this;
    }

    async stop() {
        await new Promise((resolve) => this.server?.close(resolve));
    }
}

export class SqsConsumerPoller {
    constructor({ sqs, queueUrl, handler }) {
        this.sqs = sqs;
        this.queueUrl = queueUrl;
        this.handler = handler;
        this.invocations = [];
        this.running = false;
    }

    start() {
        this.running = true;
        this.loop = this.#loop();
        return this;
    }

    async stop() {
        this.running = false;
        await this.loop;
    }

    async #loop() {
        while (this.running) {
            let received;
            try {
                received = await this.sqs.send(new ReceiveMessageCommand({
                    QueueUrl: this.queueUrl, MaxNumberOfMessages: 1, WaitTimeSeconds: 1,
                    MessageAttributeNames: ['All'], AttributeNames: ['All'],
                }));
            } catch {
                await new Promise((r) => setTimeout(r, 200));
                continue;
            }
            for (const message of received.Messages ?? []) {
                const event = {
                    Records: [{
                        messageId: message.MessageId,
                        receiptHandle: message.ReceiptHandle,
                        body: message.Body,
                        attributes: message.Attributes ?? {},
                        messageAttributes: Object.fromEntries(Object.entries(message.MessageAttributes ?? {}).map(([k, v]) => [
                            k, { stringValue: v.StringValue, dataType: v.DataType, stringListValues: [], binaryListValues: [] },
                        ])),
                        md5OfBody: message.MD5OfBody,
                        eventSource: 'aws:sqs',
                        eventSourceARN: 'arn:aws:sqs:us-east-1:000000000000:payment-events',
                        awsRegion: 'us-east-1',
                    }],
                };
                let paymentId;
                try { paymentId = JSON.parse(message.Body).paymentId; } catch { /* corpo inválido */ }
                const record = { messageId: message.MessageId, paymentId, receiveCount: Number(message.Attributes?.ApproximateReceiveCount ?? 0), ok: false };
                try {
                    await this.handler(event, {});
                    record.ok = true;
                    await this.sqs.send(new DeleteMessageCommand({ QueueUrl: this.queueUrl, ReceiptHandle: message.ReceiptHandle }));
                } catch (err) {
                    record.error = err?.name ?? 'Error';
                }
                this.invocations.push(record);
            }
        }
    }
}
