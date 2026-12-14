/**
 * REGRAS DE NEGÓCIO DE PAGAMENTO, comprovadas com o backend real, MongoDB real e WebSocket real (E2E local).
 *
 * BALCÃO (AT_COUNTER): dinheiro, PIX presencial, crédito e débito. O cliente escolhe a forma e confirma; o pedido é
 *   gravado e vai IMEDIATAMENTE para a cozinha pelo WebSocket. Nenhuma cobrança online, nenhum webhook, nenhuma
 *   confirmação financeira, e o sistema nunca marca esse pagamento como pago (a cobrança é presencial).
 * ONLINE: somente PIX Copia e Cola; o pedido espera a confirmação financeira para chegar à cozinha.
 * HORÁRIO: pedidos só entre 11:00 e 15:30 de São Paulo. O horário "aberto" e o "fechado" são simulados com o relógio
 *   da política de retirada (APP_ORDER_PICKUP_POLICY_START_AT, que a aplicação recusa no perfil prod e no Render):
 *   nenhuma rota de bypass e nenhuma mudança no relógio de produção.
 */
import { describe, it, after } from 'node:test';
import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import { api, catalogIds, createOrder, login, waitFor } from '../lib/api.mjs';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { startBackend, saoPauloToday, artifactsDir } from '../lib/stack.mjs';
import { StompClient } from '../lib/stomp.mjs';
import { KITCHEN_TOPIC, kitchenListener, kitchenTicketsFor } from './orderFlow.mjs';

const METHODS = [['CASH', 'dinheiro'], ['PIX', 'PIX presencial'], ['CREDIT_CARD', 'cartão de crédito'], ['DEBIT_CARD', 'cartão de débito']];

async function orderBody({ mode, method, pickupTime = '15:15' }) {
    const { mealId, sideDishId } = await catalogIds();
    return {
        customerName: 'Cliente Regras', mealId, sideDishId, drinkIds: [], pickupTime, orderType: 'DINE_IN',
        needsDisposableCutlery: false, paymentMethod: method, paymentMode: mode,
    };
}

const post = (base, body) => api('/api/v1/orders', { method: 'POST', body, base, headers: { 'Idempotency-Key': randomUUID() } });

export function registerBusinessRules(ctx) {
    describe('Regras de negócio: balcão, online e horário (E2E local)', () => {
        const extras = [];
        after(async () => { for (const backend of extras) await backend.stop(); });

        let token;
        let kitchen;

        it('prepara o observador da cozinha (WebSocket real)', async () => {
            token = await login();
            kitchen = await kitchenListener(token);
        });

        for (const [method, label] of METHODS) {
            it(`BALCÃO em ${label}: gravado, RECEIVED e entregue à cozinha na hora, sem cobrança, webhook nem "pago"`, async () => {
                const providerCalls = ctx.openpix.requests.length;
                const lambdaCalls = ctx.consumer.invocations.length;
                const webhookCalls = ctx.webhook.responses.length;

                const order = await createOrder({ mode: 'AT_COUNTER', method, takeaway: false });
                assert.equal(order.status, 201, order.text);
                assert.equal(order.json.status, 'RECEIVED');
                assert.equal(order.json.paymentMode, 'AT_COUNTER');
                assert.equal(order.json.paymentMethod, method);
                const code = order.json.orderCode;

                // Entrega imediata pelo WebSocket: sem nenhum evento financeiro no meio.
                await kitchen.waitFor(() => kitchenTicketsFor(kitchen, code).length === 1, 5000, `ticket de balcão (${label})`);
                const ticket = kitchenTicketsFor(kitchen, code)[0].body.order;
                assert.equal(ticket.paymentMethod, method);
                assert.equal(ticket.paymentMode, 'AT_COUNTER');

                // Persistência: a modalidade escolhida fica registrada e nada diz que foi pago.
                const stored = await ctx.db.collection('orders').findOne({ order_code: code });
                assert.equal(stored.status, 'RECEIVED');
                assert.equal(stored.paymentMode, 'AT_COUNTER');
                assert.equal(stored.paymentMethod, method);
                assert.equal(stored.confirmedAt ?? null, null, 'confirmedAt só existe para pagamento online confirmado');
                assert.equal(await ctx.db.collection('payments').countDocuments({ order_code: code }), 0, 'nenhum registro de pagamento');

                // Nenhuma integração financeira participou.
                assert.equal(ctx.openpix.requests.length, providerCalls, 'provedor não foi chamado');
                assert.equal(ctx.consumer.invocations.length, lambdaCalls, 'nenhum evento na fila');
                assert.equal(ctx.webhook.responses.length, webhookCalls, 'nenhum webhook');

                // A cozinha já o lista e já pode preparar: não depende de PAID.
                const active = await api('/api/v1/kitchen/orders', { token });
                assert.ok(active.json.some((o) => o.orderCode === code));
                const preparing = await api(`/api/v1/kitchen/orders/${code}/status`, { method: 'PATCH', token, body: { newStatus: 'PREPARING' } });
                assert.equal(preparing.status, 200, preparing.text);

                // E não existe cobrança online para pedido de balcão, nem a pedido.
                const charge = await api(`/api/v1/orders/${code}/payment`, { method: 'POST' });
                assert.ok(charge.status >= 400 && charge.status < 500, `cobrança online recusada (${charge.status})`);
                assert.equal(await ctx.db.collection('payments').countDocuments({ order_code: code }), 0);
            });
        }

        it('BALCÃO sem informar paymentMode (cliente antigo) também vai direto para a cozinha', async () => {
            const body = await orderBody({ mode: undefined, method: 'CASH' });
            delete body.paymentMode;
            const order = await post(undefined, body);
            assert.equal(order.status, 201, order.text);
            assert.equal(order.json.status, 'RECEIVED');
            await kitchen.waitFor(() => kitchenTicketsFor(kitchen, order.json.orderCode).length === 1, 5000, 'ticket sem paymentMode');
        });

        for (const [method, label] of METHODS.filter(([m]) => m !== 'PIX')) {
            it(`ONLINE com ${label} é recusado e nada é gravado (online é só PIX)`, async () => {
                const before = await ctx.db.collection('orders').countDocuments();
                const res = await post(undefined, await orderBody({ mode: 'ONLINE', method }));
                assert.equal(res.status, 400, res.text);
                assert.match(res.json.message, /só aceita PIX/i);
                assert.equal(await ctx.db.collection('orders').countDocuments(), before);
            });
        }

        it('ONLINE com PIX: nasce PENDING_PAYMENT, fora da cozinha, e a cobrança é só Copia e Cola (sem URL)', async () => {
            const order = await createOrder({ mode: 'ONLINE', method: 'PIX', takeaway: false });
            assert.equal(order.status, 201, order.text);
            assert.equal(order.json.status, 'PENDING_PAYMENT');
            const code = order.json.orderCode;
            const blocked = await api(`/api/v1/kitchen/orders/${code}/status`, { method: 'PATCH', token, body: { newStatus: 'PREPARING' } });
            assert.ok(blocked.status >= 400, 'a cozinha não consegue iniciar um pedido não pago');
            const payment = await api(`/api/v1/orders/${code}/payment`, { method: 'POST' });
            assert.ok([200, 201].includes(payment.status), payment.text);
            assert.ok(payment.json.copyPaste.startsWith('000201'));
            assert.equal(payment.json.checkoutUrl ?? null, null);
            assert.equal(payment.json.paymentMethod, 'PIX');
            await new Promise((r) => setTimeout(r, 600));
            assert.equal(kitchenTicketsFor(kitchen, code).length, 0, 'não chega à cozinha antes do pagamento');
        });

        it('HORÁRIO aberto (simulado): retirada até 15:30 é aceita; 15:31, antes das 11:00 e 23:59 são recusadas', async () => {
            const accepted = await post(undefined, await orderBody({ mode: 'AT_COUNTER', method: 'CASH', pickupTime: '15:30' }));
            assert.equal(accepted.status, 201, accepted.text);
            const before = await ctx.db.collection('orders').countDocuments();
            for (const pickupTime of ['15:31', '10:59', '23:59', '00:00']) {
                const res = await post(undefined, await orderBody({ mode: 'AT_COUNTER', method: 'CASH', pickupTime }));
                assert.equal(res.status, 400, `${pickupTime}: ${res.text}`);
                assert.match(res.json.message, /Horário de retirada/);
            }
            assert.equal(await ctx.db.collection('orders').countDocuments(), before, 'nada gravado fora do horário');
        });

        it('SEM PROVEDOR de pagamento (horário aberto simulado): balcão segue normal nas 4 formas; online é recusado', async () => {
            const backend = await startBackend({
                mongoUri: ctx.infra.mongoUri, port: 8081, logName: 'backend-sem-provedor.log',
                extraEnv: { PAYMENT_PROVIDER: '', APP_PAYMENT_ONLINE_CREATION_ENABLED: 'false', APP_ORDER_PICKUP_POLICY_START_AT: `${saoPauloToday()}T12:00:00-03:00` },
            });
            extras.push(backend);
            assert.equal((await api('/api/v1/payments/availability', { base: backend.base })).json.onlineAvailable, false);

            const listener = await new StompClient(backend.wsUrl).connect({ Authorization: `Bearer ${token}` });
            listener.subscribe(KITCHEN_TOPIC);
            await new Promise((r) => setTimeout(r, 300));
            for (const [method] of METHODS) {
                const order = await post(backend.base, await orderBody({ mode: 'AT_COUNTER', method }));
                assert.equal(order.status, 201, `${method}: ${order.text}`);
                assert.equal(order.json.status, 'RECEIVED');
                await listener.waitFor(() => kitchenTicketsFor(listener, order.json.orderCode).length === 1, 5000, `ticket ${method} sem provedor`);
            }
            listener.close();

            const before = await ctx.db.collection('orders').countDocuments();
            const online = await post(backend.base, await orderBody({ mode: 'ONLINE', method: 'PIX' }));
            assert.equal(online.status, 409, online.text);
            assert.match(online.json.message, /indisponível.*balcão/i);
            assert.equal(await ctx.db.collection('orders').countDocuments(), before, 'pedido online não fica preso sem pagamento possível');
            assert.match(backend.readLog(), /PAYMENT_PROVIDER_SELECTION provider=NONE/);
            await backend.stop();
        });

        it('RESTAURANTE FECHADO (20:00 simulado): nenhum pedido é aceito, em nenhuma modalidade, e nada chega à cozinha', async () => {
            const backend = await startBackend({
                mongoUri: ctx.infra.mongoUri, port: 8082, logName: 'backend-fechado.log',
                extraEnv: { APP_ORDER_PICKUP_POLICY_START_AT: `${saoPauloToday()}T20:00:00-03:00` },
            });
            extras.push(backend);
            const listener = await new StompClient(backend.wsUrl).connect({ Authorization: `Bearer ${token}` });
            listener.subscribe(KITCHEN_TOPIC);
            await new Promise((r) => setTimeout(r, 300));
            const before = await ctx.db.collection('orders').countDocuments();
            const providerCalls = ctx.openpix.requests.length;

            for (const [mode, method] of [['AT_COUNTER', 'CASH'], ['AT_COUNTER', 'PIX'], ['AT_COUNTER', 'CREDIT_CARD'], ['AT_COUNTER', 'DEBIT_CARD'], ['ONLINE', 'PIX']]) {
                for (const pickupTime of ['12:00', '15:30', '20:30', '23:59']) {
                    const res = await post(backend.base, await orderBody({ mode, method, pickupTime }));
                    assert.equal(res.status, 400, `${mode}/${method} ${pickupTime}: ${res.text}`);
                    assert.match(res.json.message, /Horário de retirada/);
                }
            }
            await new Promise((r) => setTimeout(r, 500));
            assert.equal(await ctx.db.collection('orders').countDocuments(), before, 'nenhum pedido gravado com o restaurante fechado');
            assert.equal(listener.messagesTo(KITCHEN_TOPIC).length, 0, 'nada chegou à cozinha');
            assert.equal(ctx.openpix.requests.length, providerCalls, 'nenhuma cobrança criada');
            // O cardápio continua visível com o restaurante fechado: só o pedido é barrado.
            assert.equal((await api('/api/v1/menu', { base: backend.base })).status, 200);
            listener.close();
            await backend.stop();
        });

        it('PRODUÇÃO: o relógio simulado é recusado no perfil prod e no Render (a aplicação não sobe)', async () => {
            // Ambiente coerente de produção sem PIX: assim o relógio simulado é o ÚNICO motivo possível da recusa.
            // (Com a criação online ligada e sem provedor, outra trava de produção dispara e a ordem entre as duas
            // depende da ordem de criação dos beans.)
            const prodLike = { PAYMENT_PROVIDER: '', APP_PAYMENT_ONLINE_CREATION_ENABLED: 'false' };
            const simulatedNoon = `${saoPauloToday()}T12:00:00-03:00`;
            for (const extraEnv of [{ SPRING_PROFILES_ACTIVE: 'prod' }, { RENDER: 'true' }]) {
                const logName = `backend-relogio-${Object.keys(extraEnv)[0]}.log`;
                await assert.rejects(startBackend({
                    mongoUri: ctx.infra.mongoUri, port: 8083, logName,
                    extraEnv: { ...prodLike, ...extraEnv, APP_ORDER_PICKUP_POLICY_START_AT: simulatedNoon },
                }), /backend encerrou/);
                const log = readFileSync(join(artifactsDir, logName), 'utf8');
                assert.match(log, /app\.order\.pickup-policy\.start-at não é permitido no perfil prod nem no Render/);
            }

            // Controle: o MESMO ambiente de produção, sem o relógio simulado, sobe e responde. Prova que foi o relógio
            // que impediu a subida acima, e não outra configuração do teste.
            const control = await startBackend({
                mongoUri: ctx.infra.mongoUri, port: 8083, logName: 'backend-prod-sem-relogio.log',
                extraEnv: { ...prodLike, SPRING_PROFILES_ACTIVE: 'prod', APP_ORDER_PICKUP_POLICY_START_AT: '' },
            });
            extras.push(control);
            assert.equal((await api('/actuator/health', { base: control.base })).status, 200);
            assert.equal((await api('/api/v1/payments/availability', { base: control.base })).json.onlineAvailable, false);
            await control.stop();
            kitchen.close();
        });
    });
}
