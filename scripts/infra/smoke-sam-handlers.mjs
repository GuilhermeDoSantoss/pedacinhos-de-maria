/**
 * Smoke dos pacotes gerados pelo `sam build` (o que de fato iria para a AWS), sem AWS e sem rede.
 * Uso: node scripts/infra/smoke-sam-handlers.mjs <diretório do sam build>
 *
 * Confere que cada pacote tem só o handler, que o handler carrega e que os caminhos fail-closed respondem como o
 * contrato manda: webhook sem configuração = 500, sem assinatura = 401, assinatura válida sem fila alcançável = 500
 * (nunca 200); consumer com mensagem inválida ou sem configuração = erro (a SQS reentrega e leva à DLQ).
 */
import { readdirSync } from 'node:fs';
import { createRequire } from 'node:module';
import { join, resolve } from 'node:path';
import { generateKeyPairSync, sign } from 'node:crypto';
import assert from 'node:assert/strict';

const buildDir = resolve(process.argv[2] ?? '.aws-sam/build');
const require = createRequire(import.meta.url);
const results = [];
async function check(name, fn) {
    try {
        await fn();
        results.push(`OK    ${name}`);
    } catch (err) {
        results.push(`FALHA ${name}: ${err.message}`);
    }
}

for (const fn of ['WebhookFunction', 'ConsumerFunction']) {
    await check(`${fn}: pacote contém só handler.js`, () => {
        assert.deepEqual(readdirSync(join(buildDir, fn)).filter((f) => !f.startsWith('.')), ['handler.js']);
    });
}

const webhook = require(join(buildDir, 'WebhookFunction', 'handler.js')).handler;
const consumer = require(join(buildDir, 'ConsumerFunction', 'handler.js')).handler;
const { publicKey, privateKey } = generateKeyPairSync('rsa', { modulusLength: 2048 });
const event = (body, headers = {}) => ({ version: '2.0', rawPath: '/webhooks/openpix', headers, body, isBase64Encoded: false,
    requestContext: { http: { method: 'POST', path: '/webhooks/openpix' } } });
const body = JSON.stringify({ event: 'OPENPIX:CHARGE_COMPLETED', charge: { correlationID: 'smoke-1', status: 'COMPLETED', value: 100 } });

await check('webhook sem configuração responde 500', async () => {
    delete process.env.PAYMENT_EVENTS_QUEUE_URL;
    delete process.env.OPENPIX_WEBHOOK_PUBLIC_KEY;
    assert.equal((await webhook(event(body))).statusCode, 500);
});
process.env.PAYMENT_EVENTS_QUEUE_URL = 'http://127.0.0.1:1/000000000000/inexistente';
process.env.OPENPIX_WEBHOOK_PUBLIC_KEY = Buffer.from(publicKey.export({ type: 'spki', format: 'pem' })).toString('base64');
process.env.AWS_REGION = 'us-east-1';
process.env.AWS_ACCESS_KEY_ID = 'smoke';
process.env.AWS_SECRET_ACCESS_KEY = 'smoke';
process.env.AWS_ENDPOINT_URL_SQS = 'http://127.0.0.1:1';
await check('webhook sem assinatura responde 401', async () => {
    assert.equal((await webhook(event(body))).statusCode, 401);
});
await check('webhook com assinatura de outra chave responde 401', async () => {
    const other = generateKeyPairSync('rsa', { modulusLength: 2048 }).privateKey;
    assert.equal((await webhook(event(body, { 'x-webhook-signature': sign('sha256', Buffer.from(body), other).toString('base64') }))).statusCode, 401);
});
await check('webhook válido com a fila inalcançável responde 500 (a OpenPix reenvia)', async () => {
    const res = await webhook(event(body, { 'x-webhook-signature': sign('sha256', Buffer.from(body), privateKey).toString('base64') }));
    assert.equal(res.statusCode, 500);
});
await check('consumer sem configuração falha (mensagem volta para a fila)', async () => {
    delete process.env.SPRING_BASE_URL;
    delete process.env.CONSUMER_SPRING_HMAC_SECRET;
    await assert.rejects(consumer({ Records: [{ messageId: 'm1', body: '{}' }] }, {}));
});
await check('consumer com mensagem inválida falha', async () => {
    process.env.SPRING_BASE_URL = 'https://backend.invalid';
    process.env.CONSUMER_SPRING_HMAC_SECRET = 'x'.repeat(40);
    await assert.rejects(consumer({ Records: [{ messageId: 'm2', body: '{"schemaVersion":1}' }] }, {}));
});

console.log(results.join('\n'));
if (results.some((r) => r.startsWith('FALHA'))) process.exit(1);
