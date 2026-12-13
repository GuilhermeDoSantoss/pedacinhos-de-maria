/**
 * Fluxo completo do pedido online, de ponta a ponta, por HTTP e WebSocket reais:
 * cardápio -> pedido -> cobrança PIX (OpenPix simulada) -> webhook assinado -> Lambda webhook -> SQS ->
 * Lambda consumer -> backend (HMAC, consulta ao provedor, idempotência) -> cozinha via STOMP -> PREPARING -> READY
 * -> aviso de WhatsApp (Meta simulada). E o pedido de balcão, que vai direto para a cozinha.
 */
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { api, createOrder, login, postWebhook, waitFor, WS_URL, catalogIds } from '../lib/api.mjs';
import { StompClient } from '../lib/stomp.mjs';
import { CATALOG } from '../lib/stack.mjs';

export const KITCHEN_TOPIC = '/topic/kitchen-orders';

export async function kitchenListener(token) {
    const client = await new StompClient(WS_URL).connect({ Authorization: `Bearer ${token}` });
    client.subscribe(KITCHEN_TOPIC);
    await new Promise((r) => setTimeout(r, 300)); // SUBSCRIBE processado antes dos eventos
    return client;
}

export function kitchenTicketsFor(client, orderCode) {
    return client.messagesTo(KITCHEN_TOPIC).filter((m) => m.body?.order?.orderCode === orderCode);
}

/** Pedido online pago de ponta a ponta. Devolve o código do pedido e o paymentId (correlationID). */
export async function paidOnlineOrder(ctx, { token } = {}) {
    const order = await createOrder();
    assert.equal(order.status, 201, order.text);
    const code = order.json.orderCode;
    const payment = await api(`/api/v1/orders/${code}/payment`, { method: 'POST' });
    assert.ok([200, 201].includes(payment.status), payment.text);
    ctx.openpix.setStatus(payment.json.paymentId, 'COMPLETED');
    assert.equal(await postWebhook(ctx.webhook.url, ctx.openpix.webhook('OPENPIX:CHARGE_COMPLETED', payment.json.paymentId)), 200);
    await waitFor(async () => (await api(`/api/v1/orders/${code}/payment`)).json?.status === 'PAID', { label: `pagamento ${code} PAID` });
    return { code, paymentId: payment.json.paymentId, phone: order.phone, token };
}

export function registerOrderFlow(ctx) {
    describe('Fluxo do pedido (E2E local)', () => {
        let token;
        let kitchen;

        it('cardápio público lista pratos, acompanhamentos e bebidas com preço e imagem existente', async () => {
            const { status, json } = await api('/api/v1/menu');
            assert.equal(status, 200);
            assert.equal(json.meals[0].name, CATALOG.meal.name);
            assert.equal(json.meals[0].price, 28.9);
            const sides = (await api('/api/v1/side-dishes')).json;
            assert.ok(sides?.length >= 1 && json.drinks?.length >= 1);
            for (const item of [json.meals[0], sides[0], json.drinks[0]]) {
                const img = await fetch(`http://127.0.0.1:5500/customer-app/${item.imageUrl}`);
                assert.equal(img.status, 200, `imagem ${item.imageUrl}`);
            }
        });

        it('pedido online: persiste com total correto, aguarda pagamento e NÃO aparece para a cozinha', async () => {
            token = await login();
            kitchen = await kitchenListener(token);
            const order = await createOrder();
            assert.equal(order.status, 201, order.text);
            assert.equal(order.json.status, 'PENDING_PAYMENT');
            assert.equal(order.json.totalPrice, 28.9 + 6.5 + 5.0);

            const stored = await ctx.db.collection('orders').findOne({ order_code: order.json.orderCode });
            assert.equal(stored.status, 'PENDING_PAYMENT');
            assert.equal(stored.paymentMode, 'ONLINE');

            const active = await api('/api/v1/kitchen/orders', { token });
            assert.ok(!active.json.some((o) => o.orderCode === order.json.orderCode), 'cozinha não lista pedido não pago');
            await new Promise((r) => setTimeout(r, 500));
            assert.equal(kitchenTicketsFor(kitchen, order.json.orderCode).length, 0);
            ctx.pendingOrder = order;
        });

        it('cobrança PIX: Copia e Cola da OpenPix, valor em centavos exatos, sem URL de redirecionamento', async () => {
            const code = ctx.pendingOrder.json.orderCode;
            const res = await api(`/api/v1/orders/${code}/payment`, { method: 'POST' });
            assert.ok([200, 201].includes(res.status), res.text);
            assert.equal(res.json.status, 'PENDING');
            assert.ok(!res.json.checkoutUrl, 'sem redirecionamento');
            const charge = ctx.openpix.chargeFor(res.json.paymentId);
            assert.equal(res.json.copyPaste, charge.brCode);
            assert.equal(charge.value, 4040, 'R$ 40,40 em centavos');
            const create = ctx.openpix.requests.find((r) => r.method === 'POST');
            assert.equal(create.query, '?return_existing=true');
            assert.equal(JSON.parse(create.body).correlationID, res.json.paymentId);

            const again = await api(`/api/v1/orders/${code}/payment`, { method: 'POST' });
            assert.equal(again.json.paymentId, res.json.paymentId, 'segunda tentativa reaproveita a mesma cobrança');
            ctx.pendingPayment = res.json;
        });

        it('pagamento confirmado: webhook assinado -> Lambdas -> backend libera o pedido UMA vez para a cozinha', async () => {
            const code = ctx.pendingOrder.json.orderCode;
            const customer = await new StompClient(WS_URL).connect();
            customer.subscribe(`/topic/order-status/${code}`);
            await new Promise((r) => setTimeout(r, 300));

            ctx.openpix.setStatus(ctx.pendingPayment.paymentId, 'COMPLETED');
            const status = await postWebhook(ctx.webhook.url, ctx.openpix.webhook('OPENPIX:CHARGE_COMPLETED', ctx.pendingPayment.paymentId));
            assert.equal(status, 200);

            await kitchen.waitFor(() => kitchenTicketsFor(kitchen, code).length === 1, 20_000, 'ticket da cozinha');
            await customer.waitFor(() => customer.messages.length >= 1, 10_000, 'status do cliente');
            assert.equal(customer.messages[0].body.newStatus, 'RECEIVED');
            const payment = await api(`/api/v1/orders/${code}/payment`);
            assert.equal(payment.json.status, 'PAID');
            customer.close();
        });

        it('cozinha prepara e marca READY; o cliente acompanha pelo WebSocket', async () => {
            const code = ctx.pendingOrder.json.orderCode;
            for (const newStatus of ['PREPARING', 'READY']) {
                const res = await api(`/api/v1/kitchen/orders/${code}/status`, { method: 'PATCH', token, body: { newStatus } });
                assert.equal(res.status, 200, res.text);
                assert.equal(res.json.status, newStatus);
            }
            const backwards = await api(`/api/v1/kitchen/orders/${code}/status`, { method: 'PATCH', token, body: { newStatus: 'PREPARING' } });
            assert.ok(backwards.status >= 400, 'transição para trás é recusada');
        });

        it('aviso READY por WhatsApp: template ao telefone com consentimento, sem duplicar', async () => {
            const code = ctx.pendingOrder.json.orderCode;
            const res = await api(`/api/v1/orders/${code}/whatsapp-ready-message`, { method: 'POST', token });
            assert.equal(res.status, 204, res.text);
            const sent = ctx.meta.messages.filter((m) => m.body.biz_opaque_callback_data === code);
            assert.equal(sent.length, 1);
            assert.equal(sent[0].body.to, `+55${ctx.pendingOrder.phone}`);
            assert.equal(sent[0].body.template.name, 'pedido_pronto_retirada');
            const params = sent[0].body.template.components[0].parameters.map((p) => p.text);
            assert.ok(params.includes(code));

            // Já aceito pela API: repetir exige confirmação explícita (428) ou é recusado (409). Nunca reenvia sozinho.
            const again = await api(`/api/v1/orders/${code}/whatsapp-ready-message`, { method: 'POST', token });
            assert.ok([409, 428].includes(again.status), `segundo aviso recusado (${again.status})`);
            assert.equal(ctx.meta.messages.filter((m) => m.body.biz_opaque_callback_data === code).length, 1);
        });

        it('WhatsApp: falha do provedor não é tratada como enviada e reenvio exige confirmação', async () => {
            const { code } = await paidOnlineOrder(ctx);
            for (const newStatus of ['PREPARING', 'READY']) {
                await api(`/api/v1/kitchen/orders/${code}/status`, { method: 'PATCH', token, body: { newStatus } });
            }
            ctx.meta.injectFault({ status: 500 });
            const failed = await api(`/api/v1/orders/${code}/whatsapp-ready-message`, { method: 'POST', token });
            assert.ok([502, 503, 504].includes(failed.status), `status ${failed.status}`);
            const retry = await api(`/api/v1/orders/${code}/whatsapp-ready-message`, { method: 'POST', token });
            assert.ok([204, 428].includes(retry.status), `reenvio: ${retry.status}`);
            if (retry.status === 428) {
                const confirmed = await api(`/api/v1/orders/${code}/whatsapp-ready-message?confirmResend=true`, { method: 'POST', token });
                assert.equal(confirmed.status, 204, confirmed.text);
            }
        });

        it('opt-out pela cozinha impede o aviso de WhatsApp', async () => {
            const { code } = await paidOnlineOrder(ctx);
            const optOut = await api(`/api/v1/orders/${code}/whatsapp-opt-out`, { method: 'POST', token });
            assert.ok([200, 204].includes(optOut.status), optOut.text);
            for (const newStatus of ['PREPARING', 'READY']) {
                await api(`/api/v1/kitchen/orders/${code}/status`, { method: 'PATCH', token, body: { newStatus } });
            }
            const before = ctx.meta.messages.length;
            const res = await api(`/api/v1/orders/${code}/whatsapp-ready-message`, { method: 'POST', token });
            assert.ok(res.status >= 400, `aviso recusado após opt-out (${res.status})`);
            assert.equal(ctx.meta.messages.length, before);
        });

        it('pedido de balcão (dinheiro, cartão, PIX presencial) vai direto para a cozinha, sem cobrança online', async () => {
            for (const method of ['CASH', 'CREDIT_CARD', 'DEBIT_CARD', 'PIX']) {
                const order = await createOrder({ mode: 'AT_COUNTER', method, takeaway: false });
                assert.equal(order.status, 201, order.text);
                assert.equal(order.json.status, 'RECEIVED');
                await kitchen.waitFor(() => kitchenTicketsFor(kitchen, order.json.orderCode).length === 1, 10_000, `balcão ${method}`);
                const payment = await api(`/api/v1/orders/${order.json.orderCode}/payment`, { method: 'POST' });
                assert.ok(payment.status >= 400, 'balcão não cria cobrança online');
            }
            kitchen.close();
        });

        it('Idempotency-Key: a mesma tentativa não cria pedido em dobro', async () => {
            const key = crypto.randomUUID();
            const first = await createOrder({ idempotencyKey: key, takeaway: false });
            assert.equal(first.status, 201, first.text);
            const { mealId } = await catalogIds();
            assert.ok(mealId);
            const replay = await api('/api/v1/orders', { method: 'POST', body: first.request, headers: { 'Idempotency-Key': key } });
            assert.equal(replay.json.orderCode, first.json.orderCode);
            assert.equal(await ctx.db.collection('orders').countDocuments({ idempotency_key: key }), 1);
        });
    });
}
