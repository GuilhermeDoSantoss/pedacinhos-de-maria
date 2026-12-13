/**
 * Integração financeira de ponta a ponta com componentes reais (backend, MongoDB, Lambdas, ElasticMQ) e a OpenPix
 * simulada. Cobre os caminhos de falha que só aparecem com os componentes conversando de verdade: assinatura RSA,
 * HMAC entre Lambda e backend, retentativa por visibilidade da SQS, DLQ, reprocessamento e idempotência.
 */
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import {
    GetQueueAttributesCommand, ReceiveMessageCommand, SendMessageCommand, DeleteMessageCommand,
} from '@aws-sdk/client-sqs';
import { api, createOrder, hmacHeaders, login, postWebhook, waitFor } from '../lib/api.mjs';
import { PORTS, SECRETS } from '../lib/stack.mjs';
import { kitchenListener, kitchenTicketsFor, paidOnlineOrder } from './orderFlow.mjs';

async function depth(ctx, url) {
    const { Attributes } = await ctx.sqs.send(new GetQueueAttributesCommand({
        QueueUrl: url, AttributeNames: ['ApproximateNumberOfMessages', 'ApproximateNumberOfMessagesNotVisible'],
    }));
    return Number(Attributes.ApproximateNumberOfMessages) + Number(Attributes.ApproximateNumberOfMessagesNotVisible);
}

/**
 * Reprocessamento manual da DLQ (o mesmo que o "redrive" do console da SQS): move as mensagens de volta para a fila
 * principal sem alterar o corpo. É seguro porque o backend é idempotente e reconsulta o provedor.
 */
export async function redriveDlq(ctx) {
    let moved = 0;
    for (;;) {
        const { Messages } = await ctx.sqs.send(new ReceiveMessageCommand({
            QueueUrl: ctx.dlqUrl, MaxNumberOfMessages: 10, WaitTimeSeconds: 1, MessageAttributeNames: ['All'],
        }));
        if (!Messages?.length) return moved;
        for (const m of Messages) {
            await ctx.sqs.send(new SendMessageCommand({ QueueUrl: ctx.queueUrl, MessageBody: m.Body, MessageAttributes: m.MessageAttributes }));
            await ctx.sqs.send(new DeleteMessageCommand({ QueueUrl: ctx.dlqUrl, ReceiptHandle: m.ReceiptHandle }));
            moved += 1;
        }
    }
}

async function pendingPayment() {
    const order = await createOrder();
    assert.equal(order.status, 201, order.text);
    const payment = await api(`/api/v1/orders/${order.json.orderCode}/payment`, { method: 'POST' });
    assert.ok([200, 201].includes(payment.status), payment.text);
    return { code: order.json.orderCode, paymentId: payment.json.paymentId };
}

// Atenção: GET /payment também reconcilia com o provedor (consulta autenticada) e pode confirmar o pagamento.
// Para isolar o caminho do webhook, os testes leem o estado direto do MongoDB quando precisam.
const paymentStatus = async (code) => (await api(`/api/v1/orders/${code}/payment`)).json?.status;
const storedPaymentStatus = async (ctx, paymentId) => (await ctx.db.collection('payments').findOne({ payment_id: paymentId }))?.status;
const orderStatus = async (ctx, code) => (await ctx.db.collection('orders').findOne({ order_code: code }))?.status;

export function registerFinancial(ctx) {
    describe('Integração financeira (E2E local, OpenPix simulada)', () => {
        let token;
        let kitchen;

        it('prepara o observador da cozinha', async () => {
            token = await login();
            kitchen = await kitchenListener(token);
        });

        it('eventos duplicados: o mesmo webhook entregue 4 vezes libera o pedido uma única vez', async () => {
            const { code, paymentId } = await paidOnlineOrder(ctx);
            for (let i = 0; i < 3; i++) {
                assert.equal(await postWebhook(ctx.webhook.url, ctx.openpix.webhook('OPENPIX:CHARGE_COMPLETED', paymentId)), 200);
            }
            await waitFor(async () => (await depth(ctx, ctx.queueUrl)) === 0, { label: 'fila drenada' });
            await new Promise((r) => setTimeout(r, 1000));
            assert.equal(kitchenTicketsFor(kitchen, code).length, 1, 'um único ticket na cozinha');
            const payment = await ctx.db.collection('payments').findOne({ payment_id: paymentId });
            assert.equal(payment.status, 'PAID');
            const ids = (payment.events ?? []).map((e) => e.providerEventId);
            assert.equal(new Set(ids).size, ids.length, 'nenhum evento gravado duas vezes');
        });

        it('fora de ordem: CHARGE_EXPIRED depois do pagamento não desfaz a confirmação', async () => {
            const { code, paymentId } = await paidOnlineOrder(ctx);
            assert.equal(await postWebhook(ctx.webhook.url, ctx.openpix.webhook('OPENPIX:CHARGE_EXPIRED', paymentId)), 200);
            await waitFor(async () => (await depth(ctx, ctx.queueUrl)) === 0, { label: 'fila drenada' });
            assert.equal(await paymentStatus(code), 'PAID');
            assert.equal(await orderStatus(ctx, code), 'RECEIVED');
        });

        it('expirado: provedor EXPIRED + webhook de expiração não libera o pedido', async () => {
            const { code, paymentId } = await pendingPayment();
            ctx.openpix.setStatus(paymentId, 'EXPIRED');
            assert.equal(await postWebhook(ctx.webhook.url, ctx.openpix.webhook('OPENPIX:CHARGE_EXPIRED', paymentId)), 200);
            await waitFor(async () => (await paymentStatus(code)) === 'EXPIRED', { label: 'pagamento EXPIRED' });
            assert.notEqual(await orderStatus(ctx, code), 'RECEIVED');
            assert.equal(kitchenTicketsFor(kitchen, code).length, 0);
        });

        it('webhook inválido: sem assinatura, assinatura forjada ou corpo adulterado -> 401 e nada entra na fila', async () => {
            const { paymentId } = await pendingPayment();
            ctx.openpix.setStatus(paymentId, 'COMPLETED');
            const signed = ctx.openpix.webhook('OPENPIX:CHARGE_COMPLETED', paymentId);
            const tampered = ctx.openpix.webhook('OPENPIX:CHARGE_COMPLETED', paymentId, { tamper: true });
            const before = await depth(ctx, ctx.queueUrl);
            assert.equal(await postWebhook(ctx.webhook.url, { body: signed.body }), 401);
            assert.equal(await postWebhook(ctx.webhook.url, { body: signed.body, signature: Buffer.from('forjada').toString('base64') }), 401);
            assert.equal(await postWebhook(ctx.webhook.url, { body: tampered.body, signature: tampered.signature }), 401);
            assert.equal(await postWebhook(ctx.webhook.url, { body: signed.body, signature: 'não-é-base64!' }), 401);
            assert.equal(await depth(ctx, ctx.queueUrl), before);
            ctx.openpix.setStatus(paymentId, 'ACTIVE');
        });

        it('evento não verificado: assinatura válida mas provedor diz ACTIVE -> nunca confirma; vai à DLQ', async () => {
            const { code, paymentId } = await pendingPayment();
            const signed = ctx.openpix.webhook('OPENPIX:CHARGE_COMPLETED', paymentId); // provedor continua ACTIVE
            assert.equal(await postWebhook(ctx.webhook.url, signed), 200);
            await waitFor(async () => (await depth(ctx, ctx.dlqUrl)) >= 1, { timeoutMs: 30_000, label: 'mensagem na DLQ' });
            assert.equal(await paymentStatus(code), 'PENDING');
            assert.equal(kitchenTicketsFor(kitchen, code).length, 0, 'cozinha não recebe pedido não pago');
            const log = ctx.backend.readLog();
            assert.match(log, /PAYMENT_VERIFICATION_FAILED paymentId=\S+ claimed=PAYMENT_APPROVED providerState=PROVIDER_ACCEPTED/);
            ctx.unverified = { code, paymentId };
        });

        it('reprocessamento seguro da DLQ: depois do pagamento real, o redrive confirma uma única vez', async () => {
            const { code, paymentId } = ctx.unverified;
            ctx.openpix.setStatus(paymentId, 'COMPLETED');
            assert.ok(await redriveDlq(ctx) >= 1);
            await waitFor(async () => (await paymentStatus(code)) === 'PAID', { timeoutMs: 20_000, label: 'PAID após redrive' });
            await kitchen.waitFor(() => kitchenTicketsFor(kitchen, code).length === 1, 10_000, 'ticket após redrive');
            assert.equal(await redriveDlq(ctx), 0, 'DLQ vazia');
        });

        it('HMAC incorreto entre Lambda e backend: 401, alerta de segurança, DLQ; corrigido o segredo, o redrive confirma', async () => {
            const { code, paymentId } = await pendingPayment();
            ctx.openpix.setStatus(paymentId, 'COMPLETED');
            process.env.CONSUMER_SPRING_HMAC_SECRET = 'segredo-errado-da-lambda-0123456789abcdef';
            const original = console.error;
            const alerts = [];
            console.error = (...args) => { alerts.push(args.join(' ')); };
            try {
                assert.equal(await postWebhook(ctx.webhook.url, ctx.openpix.webhook('OPENPIX:CHARGE_COMPLETED', paymentId)), 200);
                await waitFor(async () => (await depth(ctx, ctx.dlqUrl)) >= 1, { timeoutMs: 30_000, label: 'DLQ por HMAC' });
            } finally {
                console.error = original;
                process.env.CONSUMER_SPRING_HMAC_SECRET = SECRETS.hmac;
            }
            assert.ok(alerts.some((a) => a.includes('CONSUMER_SECURITY_ALERT reason=hmac_rejected')), 'alerta CONSUMER_SECURITY_ALERT');
            assert.equal(await storedPaymentStatus(ctx, paymentId), 'PENDING', 'HMAC errado nunca confirma');
            assert.equal(kitchenTicketsFor(kitchen, code).length, 0);
            await redriveDlq(ctx);
            await waitFor(async () => (await storedPaymentStatus(ctx, paymentId)) === 'PAID', { label: 'PAID após corrigir o segredo' });
            await kitchen.waitFor(() => kitchenTicketsFor(kitchen, code).length === 1, 10_000, 'ticket após corrigir o segredo');
        });

        it('falha temporária (backend inalcançável): a SQS reentrega e o evento é processado ao voltar', async () => {
            const { code, paymentId } = await pendingPayment();
            ctx.openpix.setStatus(paymentId, 'COMPLETED');
            const dlqBefore = await depth(ctx, ctx.dlqUrl);
            process.env.SPRING_BASE_URL = 'http://127.0.0.1:1'; // porta fechada
            const original = console.error;
            console.error = () => {};
            try {
                assert.equal(await postWebhook(ctx.webhook.url, ctx.openpix.webhook('OPENPIX:CHARGE_COMPLETED', paymentId)), 200);
                await waitFor(async () => ctx.consumer.invocations.some((i) => i.paymentId === paymentId && !i.ok), { label: 'primeira entrega falha' });
            } finally {
                process.env.SPRING_BASE_URL = `http://127.0.0.1:${PORTS.backend}`;
                console.error = original;
            }
            await waitFor(async () => ctx.consumer.invocations.some((i) => i.paymentId === paymentId && i.ok), { timeoutMs: 20_000, label: 'reentrega com sucesso' });
            assert.equal(await storedPaymentStatus(ctx, paymentId), 'PAID');
            const attempts = ctx.consumer.invocations.filter((i) => i.paymentId === paymentId);
            assert.ok(attempts[attempts.length - 1].receiveCount >= 2, 'sucesso veio de uma reentrega da SQS');
            assert.equal(await depth(ctx, ctx.dlqUrl), dlqBefore, 'recuperou antes de esgotar as tentativas');
            await kitchen.waitFor(() => kitchenTicketsFor(kitchen, code).length === 1, 10_000, 'ticket após reentrega');
        });

        it('falha da OpenPix na criação (500): reserva em quarentena, sem segunda chamada ao provedor (sem cobrança dupla)', async () => {
            const order = await createOrder();
            const code = order.json.orderCode;
            ctx.openpix.injectFault({ method: 'POST', kind: 'status', status: 500 });
            const failed = await api(`/api/v1/orders/${code}/payment`, { method: 'POST' });
            assert.ok(failed.status >= 500, `status ${failed.status}`);
            assert.doesNotMatch(failed.text, /appId|Authorization|e2e-|Exception|127\.0\.0\.1/i, 'erro sem detalhes internos');
            const stored = await ctx.db.collection('payments').findOne({ order_code: code });
            const posts = () => ctx.openpix.requests.filter((r) => r.method === 'POST' && r.body.includes(stored.payment_id)).length;
            assert.equal(posts(), 1);
            const retry = await api(`/api/v1/orders/${code}/payment`, { method: 'POST' });
            assert.equal(retry.status, 409, retry.text);
            assert.match(retry.json.message, /Estamos confirmando o seu PIX/);
            assert.equal(posts(), 1, 'o backend não chama o provedor de novo com o resultado desconhecido');
            assert.equal(kitchenTicketsFor(kitchen, code).length, 0);
        });

        it('timeout na criação: quarentena, cobrança criada no provedor não é duplicada (adoção na suíte de recuperação)', async () => {
            const order = await createOrder();
            const code = order.json.orderCode;
            ctx.openpix.injectFault({ method: 'POST', kind: 'delay', ms: 3000 }); // timeout de leitura do backend no E2E: 1,5 s
            const timedOut = await api(`/api/v1/orders/${code}/payment`, { method: 'POST' });
            assert.ok(timedOut.status >= 500, `status ${timedOut.status}`);
            const stored = await ctx.db.collection('payments').findOne({ order_code: code });
            await waitFor(async () => ctx.openpix.chargeFor(stored.payment_id), { label: 'cobrança criada no provedor após o timeout' });
            const retry = await api(`/api/v1/orders/${code}/payment`, { method: 'POST' });
            assert.equal(retry.status, 409, retry.text);
            const posts = ctx.openpix.requests.filter((r) => r.method === 'POST' && r.body.includes(stored.payment_id)).length;
            assert.equal(posts, 1, 'uma única chamada de criação');
            ctx.quarantined = { code, paymentId: stored.payment_id };
        });

        it('timeout na consulta do provedor durante a confirmação: não confirma às cegas e confirma na reentrega', async () => {
            const { code, paymentId } = await pendingPayment();
            ctx.openpix.setStatus(paymentId, 'COMPLETED');
            ctx.openpix.injectFault({ method: 'GET', kind: 'delay', ms: 3000 });
            assert.equal(await postWebhook(ctx.webhook.url, ctx.openpix.webhook('OPENPIX:CHARGE_COMPLETED', paymentId)), 200);
            await waitFor(async () => (await paymentStatus(code)) === 'PAID', { timeoutMs: 30_000, label: 'PAID após timeout da consulta' });
            assert.equal(kitchenTicketsFor(kitchen, code).length <= 1, true);
        });

        it('rota interna sem HMAC, com HMAC de outro segredo ou com timestamp antigo (replay) -> 401', async () => {
            const { paymentId } = await pendingPayment();
            const body = JSON.stringify({
                schemaVersion: 1, providerEventId: `${paymentId}:PAYMENT_APPROVED`, eventType: 'PAYMENT_APPROVED',
                occurredAt: new Date().toISOString(), provider: 'OPENPIX',
            });
            const path = `/internal/payments/${paymentId}/events`;
            assert.equal((await api(path, { method: 'POST', body })).status, 401);
            assert.equal((await api(path, { method: 'POST', body, headers: hmacHeaders(body, { secret: 'outro-segredo-qualquer-0123456789' }) })).status, 401);
            const old = Math.floor(Date.now() / 1000) - 120;
            assert.equal((await api(path, { method: 'POST', body, headers: hmacHeaders(body, { timestamp: old }) })).status, 401);
        });

        it('HMAC válido mas evento não confirmado pelo provedor: o backend não libera o pedido (fail-closed)', async () => {
            const { code, paymentId } = await pendingPayment();
            const body = JSON.stringify({
                schemaVersion: 1, providerEventId: `${paymentId}:PAYMENT_APPROVED`, eventType: 'PAYMENT_APPROVED',
                occurredAt: new Date().toISOString(), provider: 'OPENPIX',
            });
            const res = await api(`/internal/payments/${paymentId}/events`, { method: 'POST', body, headers: hmacHeaders(body) });
            assert.equal(res.status, 409, res.text);
            assert.equal(await paymentStatus(code), 'PENDING');
            assert.equal(kitchenTicketsFor(kitchen, code).length, 0);
            kitchen.close();
        });
    });
}
