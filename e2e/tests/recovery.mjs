/**
 * Recuperação idempotente com o backend reiniciado com a reconciliação automática LIGADA
 * (APP_PAYMENT_RECOVERY_ENABLED=true; em produção o padrão é desligado, ver docs/operations/FINALIZACAO-PROJETO.md).
 *
 * 1. Webhook perdido: o provedor diz COMPLETED, nenhum webhook chega e ninguém consulta a tela; o agendador confirma
 *    pela consulta autenticada ao provedor e a cozinha recebe o pedido uma vez.
 * 2. Reserva em quarentena (timeout na criação): o runner operacional (perfil p4-ops) inspeciona sem escrever, recusa
 *    escrever sem --p4.confirm=ESCREVER e adota a cobrança que o provedor confirma; o cliente volta a ver o PIX.
 * 3. Reinício do backend no meio do fluxo: o pedido pago antes da queda continua íntegro.
 */
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { readdirSync } from 'node:fs';
import { join } from 'node:path';
import { api, createOrder, login, waitFor } from '../lib/api.mjs';
import { startBackend, repoRoot, SECRETS } from '../lib/stack.mjs';
import { kitchenListener, kitchenTicketsFor } from './orderFlow.mjs';

/**
 * Executa o PaymentOperationsRunner (perfil p4-ops) num processo à parte. Assíncrono de propósito: a OpenPix
 * simulada roda neste mesmo processo do Node e precisa continuar respondendo enquanto o runner a consulta.
 */
function runOps(ctx, args) {
    const jar = join(repoRoot, 'target', readdirSync(join(repoRoot, 'target')).find((f) => /^pedacinho-backend-.*\.jar$/.test(f)));
    return new Promise((resolve) => {
        const proc = spawn('java', ['-jar', jar, ...args], {
            env: {
                PATH: process.env.PATH, HOME: process.env.HOME, JAVA_TOOL_OPTIONS: process.env.JAVA_TOOL_OPTIONS ?? '',
                SPRING_PROFILES_ACTIVE: 'p4-ops',
                PORT: '0', // o contexto web é necessário (SecurityConfig); porta aleatória para não colidir com o backend
                MONGODB_URI: `${ctx.infra.mongoUri.replace(/\/$/, '')}/pt_test_e2e`,
                JWT_SECRET: SECRETS.jwt,
                PAYMENT_EVENTS_HMAC_SECRET: SECRETS.hmac,
                PAYMENT_PROVIDER: 'openpix',
                APP_OPENPIX_BASE_URL: ctx.openpix.baseUrl,
                APP_OPENPIX_APP_ID: SECRETS.openpixAppId,
            },
        });
        let output = '';
        proc.stdout.on('data', (d) => { output += d; });
        proc.stderr.on('data', (d) => { output += d; });
        const timer = setTimeout(() => proc.kill('SIGKILL'), 120_000);
        proc.on('exit', (code) => {
            clearTimeout(timer);
            resolve({ code, output });
        });
    });
}

export function registerRecovery(ctx) {
    describe('Recuperação idempotente (E2E local, reconciliação ligada)', () => {
        let kitchen;

        it('reinicia o backend com APP_PAYMENT_RECOVERY_ENABLED=true', async () => {
            await ctx.backend.stop();
            ctx.backend = await startBackend({
                mongoUri: ctx.infra.mongoUri,
                logName: 'backend-recovery.log',
                extraEnv: {
                    APP_PAYMENT_RECOVERY_ENABLED: 'true',
                    APP_PAYMENT_RECOVERY_INITIAL_DELAY: 'PT2S',
                    APP_PAYMENT_RECOVERY_INTERVAL: 'PT3S',
                },
            });
            kitchen = await kitchenListener(await login());
        });

        it('o pedido pago antes do reinício continua pago e na cozinha', async () => {
            const code = ctx.pendingOrder.json.orderCode;
            const order = await ctx.db.collection('orders').findOne({ order_code: code });
            assert.ok(['READY', 'DELIVERED'].includes(order.status), order.status);
            assert.equal((await api(`/api/v1/orders/${code}/payment`)).json.status, 'PAID');
        });

        it('webhook perdido: o agendador confirma pela consulta ao provedor, uma única vez', async () => {
            const order = await createOrder();
            const code = order.json.orderCode;
            const payment = await api(`/api/v1/orders/${code}/payment`, { method: 'POST' });
            ctx.openpix.setStatus(payment.json.paymentId, 'COMPLETED'); // nenhum webhook é enviado
            await waitFor(async () => (await ctx.db.collection('payments').findOne({ payment_id: payment.json.paymentId }))?.status === 'PAID',
                { timeoutMs: 30_000, label: 'reconciliação automática' });
            await kitchen.waitFor(() => kitchenTicketsFor(kitchen, code).length === 1, 15_000, 'ticket após reconciliação');
            await new Promise((r) => setTimeout(r, 4000)); // mais um ciclo do agendador
            assert.equal(kitchenTicketsFor(kitchen, code).length, 1, 'ciclos seguintes não liberam de novo');
        });

        /** Cria uma reserva em quarentena: a OpenPix cria a cobrança, mas responde depois do timeout do backend. */
        async function quarantine() {
            const order = await createOrder();
            const code = order.json.orderCode;
            ctx.openpix.injectFault({ method: 'POST', kind: 'delay', ms: 3000 });
            const timedOut = await api(`/api/v1/orders/${code}/payment`, { method: 'POST' });
            assert.ok(timedOut.status >= 500, `status ${timedOut.status}`);
            const stored = await ctx.db.collection('payments').findOne({ order_code: code });
            await waitFor(async () => ctx.openpix.chargeFor(stored.payment_id), { label: 'cobrança criada no provedor' });
            assert.equal((await api(`/api/v1/orders/${code}/payment`, { method: 'POST' })).status, 409, 'em quarentena');
            return { code, paymentId: stored.payment_id, before: stored };
        }

        it('quarentena: inspect só lê e adopt sem --p4.confirm=ESCREVER é recusado', async () => {
            const { paymentId, before } = await quarantine();
            const inspect = await runOps(ctx, ['--p4.action=inspect', `--p4.paymentId=${paymentId}`]);
            assert.equal(inspect.code, 0, inspect.output.slice(-2000));
            assert.doesNotMatch(inspect.output, /000201/, 'não imprime o PIX Copia e Cola');
            assert.equal((await ctx.db.collection('payments').findOne({ payment_id: paymentId })).status, before.status);
            const refused = await runOps(ctx, ['--p4.action=adopt', `--p4.paymentId=${paymentId}`, `--p4.chargeId=${paymentId}`]);
            assert.notEqual(refused.code, 0, 'escrever exige --p4.confirm=ESCREVER');
            assert.equal((await ctx.db.collection('payments').findOne({ payment_id: paymentId })).status, before.status);
            ctx.quarantinedForAdoption = paymentId;
        });

        it('quarentena, cobrança não paga: a adoção a encerra pela reconciliação e o PIX nunca é entregue ao cliente', async () => {
            const paymentId = ctx.quarantinedForAdoption;
            const adopt = await runOps(ctx, ['--p4.action=adopt', `--p4.paymentId=${paymentId}`, `--p4.chargeId=${paymentId}`, '--p4.confirm=ESCREVER']);
            assert.equal(adopt.code, 0, adopt.output.slice(-3000));
            await waitFor(async () => (await ctx.db.collection('payments').findOne({ payment_id: paymentId }))?.status === 'EXPIRED',
                { timeoutMs: 30_000, label: 'cobrança adotada encerrada' });
            const stored = await ctx.db.collection('payments').findOne({ payment_id: paymentId });
            assert.ok(!stored.copy_paste, 'PIX adotado não é entregue ao cliente');
            assert.ok(ctx.openpix.requests.some((r) => r.method === 'DELETE' && r.path.includes(paymentId)), 'cancelada no provedor');
            assert.equal(ctx.openpix.requests.filter((r) => r.method === 'POST' && r.body.includes(paymentId)).length, 1, 'nenhuma cobrança nova');
            assert.equal(kitchenTicketsFor(kitchen, stored.order_code).length, 0);
        });

        it('quarentena, cobrança já paga: a adoção leva a PAID e libera a cozinha uma única vez', async () => {
            const { code, paymentId } = await quarantine();
            ctx.openpix.setStatus(paymentId, 'COMPLETED'); // o cliente pagou o PIX que recebeu antes do timeout
            const adopt = await runOps(ctx, ['--p4.action=adopt', `--p4.paymentId=${paymentId}`, `--p4.chargeId=${paymentId}`, '--p4.confirm=ESCREVER']);
            assert.equal(adopt.code, 0, adopt.output.slice(-3000));
            await waitFor(async () => (await ctx.db.collection('payments').findOne({ payment_id: paymentId }))?.status === 'PAID',
                { timeoutMs: 30_000, label: 'adotada e paga' });
            await kitchen.waitFor(() => kitchenTicketsFor(kitchen, code).length === 1, 15_000, 'ticket após adoção');
            await new Promise((r) => setTimeout(r, 4000));
            assert.equal(kitchenTicketsFor(kitchen, code).length, 1);
            kitchen.close();
        });
    });
}
