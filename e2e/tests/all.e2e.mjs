/**
 * E2E LOCAL sem provedores externos (classificação: "E2E local", ver e2e/README.md).
 * Sobe a stack uma única vez e executa as suítes em sequência. Nenhuma chamada sai da máquina.
 */
import { before, after } from 'node:test';
import { startStack } from '../lib/stack.mjs';
import { loadHandler, WebhookGateway, SqsConsumerPoller } from '../lib/lambdas.mjs';
import { PORTS, SECRETS } from '../lib/stack.mjs';
import { registerOrderFlow } from './orderFlow.mjs';
import { registerFinancial } from './financial.mjs';
import { registerBusinessRules } from './businessRules.mjs';
import { registerSecurity, registerLogAudit } from './security.mjs';
import { registerBrowser } from './browser.mjs';
import { registerRecovery } from './recovery.mjs';

export const ctx = {};

before(async () => {
    const stack = await startStack();
    // Ambiente das Lambdas, como o template SAM define (os handlers leem process.env a cada invocação).
    process.env.PAYMENT_EVENTS_QUEUE_URL = stack.queueUrl;
    process.env.OPENPIX_WEBHOOK_PUBLIC_KEY = stack.openpix.publicKeyBase64;
    process.env.SPRING_BASE_URL = `http://127.0.0.1:${PORTS.backend}`;
    process.env.CONSUMER_SPRING_HMAC_SECRET = SECRETS.hmac;
    const webhook = await new WebhookGateway({ handler: loadHandler('webhook-lambda') }).start(PORTS.webhook);
    const consumer = new SqsConsumerPoller({ sqs: stack.sqs, queueUrl: stack.queueUrl, handler: loadHandler('consumer-lambda') }).start();
    Object.assign(ctx, stack, { webhook, consumer });
}, { timeout: 300_000 });

after(async () => {
    await ctx.consumer?.stop();
    await ctx.webhook?.stop();
    await ctx.backend?.stop(); // a suíte de recuperação troca o processo do backend
    await ctx.stop?.();
}, { timeout: 120_000 });

registerOrderFlow(ctx);
registerFinancial(ctx);
registerBusinessRules(ctx);
registerSecurity(ctx);
registerBrowser(ctx);
registerRecovery(ctx); // reinicia o backend com a reconciliação automática ligada
registerLogAudit(ctx); // por último: confere os logs de todas as etapas
