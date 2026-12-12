import test, { mock, beforeEach, afterEach } from 'node:test';
import assert from 'node:assert/strict';
import { JSDOM } from 'jsdom';

const dom = new JSDOM('<!doctype html><body></body>', { url: 'http://localhost/' });
const visited = [];
const fakeLocation = { assign: (url) => visited.push(url), search: '', pathname: '/', hostname: 'localhost' };
globalThis.window = new Proxy(dom.window, {
    get(target, prop) {
        if (prop === 'location') return fakeLocation;
        const value = target[prop];
        return typeof value === 'function' ? value.bind(target) : value;
    },
});
globalThis.document = dom.window.document;
globalThis.Node = dom.window.Node;
globalThis.CustomEvent = dom.window.CustomEvent;
globalThis.localStorage = dom.window.localStorage;
Object.defineProperty(globalThis, 'navigator', { value: { clipboard: { writeText: async () => {} } }, configurable: true });
dom.window.scrollTo = () => {};

const { startPixPayment, resumePixPayment } = await import('../js/components/pixPayment.js');
const { resumePendingCheckout } = await import('../js/modules/orderForm.js');
const { savePendingCheckout, loadPendingCheckout } = await import('../js/utils/pendingCheckout.js');

const START = Date.parse('2026-11-05T12:00:00Z');
const MP_URL = 'https://www.mercadopago.com.br/checkout/v1/redirect?pref_id=123-abc';
const order = { orderCode: 'AB12CD' };
const baseOrder = (status) => ({
    orderCode: 'AB12CD', status, paymentMode: 'ONLINE', customerName: 'Maria', mealName: 'Feijoada',
    totalPrice: 28.9, paymentMethod: 'PIX', orderType: 'DINE_IN', items: [],
});
const payment = (over = {}) => ({
    paymentId: 'p1', orderCode: 'AB12CD', amount: 28.9, status: 'PENDING', qrCode: null, copyPaste: null,
    checkoutUrl: MP_URL, reviewRequired: false,
    createdAt: new Date(START).toISOString(), expiresAt: new Date(START + 300_000).toISOString(), ...over,
});

const flush = async () => { for (let i = 0; i < 6; i += 1) await new Promise((r) => setImmediate(r)); };
const tick = async (ms) => {
    for (let elapsed = 0; elapsed < ms; elapsed += 500) {
        mock.timers.tick(Math.min(500, ms - elapsed));
        await flush();
    }
};

let calls;
let routes;
function stubFetch() {
    calls = [];
    globalThis.fetch = async (url, options = {}) => {
        const key = `${options.method ?? 'GET'} ${new URL(url).pathname.replace('/api/v1', '')}`;
        calls.push(key);
        const handler = routes[key];
        if (!handler) throw new Error(`rota não prevista: ${key}`);
        const out = typeof handler === 'function' ? handler() : handler;
        if (out instanceof Error) throw out;
        const [status, body, headers = {}] = out;
        return { ok: status < 300, status, headers: { get: (k) => headers[k] ?? null }, json: async () => body };
    };
}
const sequence = (...items) => () => (items.length > 1 ? items.shift() : items[0]);

let root;
let events;
const onOrderCreated = (e) => events.push(e.detail.status);
beforeEach(() => {
    mock.timers.enable({ apis: ['setTimeout', 'setInterval', 'Date'], now: START });
    localStorage.clear();
    visited.length = 0;
    fakeLocation.search = '';
    document.body.innerHTML = `
        <section id="step-menu" class="step"></section>
        <section id="step-pix" class="step hidden"></section>
        <section id="step-confirmation" class="step hidden"></section>`;
    root = document.getElementById('step-pix');
    events = [];
    window.addEventListener('order-created', onOrderCreated);
    routes = {};
    stubFetch();
});
afterEach(() => {
    window.removeEventListener('order-created', onOrderCreated);
    mock.timers.reset();
});

const visible = (id) => !document.getElementById(id).classList.contains('hidden');
const button = (label) => [...document.querySelectorAll('button')].find((b) => b.textContent.includes(label));
const paid = () => { paid.count += 1; };
paid.count = 0;
beforeEach(() => { paid.count = 0; });

// ---------------------------------------------------------------- criação e redirecionamento

test('depois de criar a cobrança o cliente é levado ao checkout do Mercado Pago, uma vez, sem e-mail no formulário', async () => {
    routes['POST /orders/AB12CD/payment'] = [201, payment()];
    routes['GET /orders/AB12CD/payment'] = [200, payment()];

    startPixPayment(root, order, paid);
    await flush();

    assert.deepEqual(visited, [], 'a navegação espera a tela ser lida');
    assert.match(root.textContent, /Mercado Pago/);
    assert.equal(root.querySelector('input'), null, 'nenhum campo, em especial de e-mail');
    assert.equal(loadPendingCheckout(), 'AB12CD');
    await tick(1_500);
    assert.deepEqual(visited, [MP_URL]);
    await tick(20_000);
    assert.deepEqual(visited, [MP_URL], 'não navega de novo');
    assert.equal(calls.filter((c) => c.startsWith('POST')).length, 1);
});

test('o botão leva ao checkout se o redirecionamento automático não aconteceu', async () => {
    routes['POST /orders/AB12CD/payment'] = [201, payment()];
    routes['GET /orders/AB12CD/payment'] = [200, payment()];
    startPixPayment(root, order, paid);
    await flush();

    button('Ir para o pagamento').click();

    assert.deepEqual(visited, [MP_URL]);
});

test('redirecionar ou voltar do checkout nunca confirma o pagamento: só o backend confirma', async () => {
    routes['POST /orders/AB12CD/payment'] = [201, payment()];
    routes['GET /orders/AB12CD/payment'] = [200, payment()];

    startPixPayment(root, order, paid);
    await tick(30_000);

    assert.equal(paid.count, 0);
    routes['GET /orders/AB12CD/payment'] = [200, payment({ status: 'PAID' })];
    await tick(5_000);
    assert.equal(paid.count, 1);
});

test('um checkout_url fora do Mercado Pago nunca é aberto', async () => {
    for (const checkoutUrl of ['https://evil.example/x', 'http://www.mercadopago.com.br/checkout', 'javascript:alert(1)']) {
        routes['POST /orders/AB12CD/payment'] = [201, payment({ checkoutUrl })];
        startPixPayment(root, order, paid);
        await tick(5_000);
        assert.deepEqual(visited, [], checkoutUrl);
        assert.match(root.textContent, /com segurança/);
    }
    assert.equal(loadPendingCheckout(), null);
});

test('a recusa do backend é mostrada ao cliente com uma nova tentativa manual', async () => {
    const message = 'O pagamento online está indisponível no momento. Procure o atendimento do restaurante.';
    routes['POST /orders/AB12CD/payment'] = [409, { message }];

    startPixPayment(root, order, paid);
    await flush();

    assert.ok(root.textContent.includes(message));
    assert.deepEqual(visited, []);
    assert.ok(button('Tentar de novo'));
    await tick(60_000);
    assert.equal(calls.filter((c) => c.startsWith('POST')).length, 1, 'não repete sozinho');
});

test('uma cobrança já encerrada oferece novo pagamento só por ação do cliente', async () => {
    routes['POST /orders/AB12CD/payment'] = sequence([201, payment()], [201, payment({ paymentId: 'p2' })]);
    routes['GET /orders/AB12CD/payment'] = [200, payment({ status: 'EXPIRED' })];

    startPixPayment(root, order, paid);
    await tick(5_000);

    assert.ok(button('Gerar novo PIX'));
    assert.equal(calls.filter((c) => c.startsWith('POST')).length, 1);
});

// ---------------------------------------------------------------- retorno do checkout

test('voltar à página só consulta: não cria cobrança nem redireciona sozinho', async () => {
    routes['GET /orders/AB12CD/payment'] = [200, payment()];

    await resumePixPayment(root, order, paid);
    await tick(10_000);

    assert.deepEqual(visited, []);
    assert.ok(!calls.some((c) => c.startsWith('POST')));
    button('Voltar ao pagamento').click();
    assert.deepEqual(visited, [MP_URL]);
});

test('retorno do checkout com pedido sem pagamento volta à tela de pagamento e descarta os parâmetros da URL', async () => {
    savePendingCheckout('AB12CD');
    fakeLocation.search = '?status=approved&external_reference=p1&payment_id=999';
    const replaced = [];
    mock.method(dom.window.history, 'replaceState', (...args) => replaced.push(args));
    routes['GET /orders/AB12CD'] = [200, baseOrder('PENDING_PAYMENT')];
    routes['GET /orders/AB12CD/payment'] = [200, payment()];

    await resumePendingCheckout();
    await flush();

    assert.ok(visible('step-pix'));
    assert.equal(visible('step-confirmation'), false, 'a página de sucesso não confirma nada');
    assert.equal(replaced.length, 1);
    assert.ok(!calls.some((c) => c.startsWith('POST')));
    assert.deepEqual(events, []);
});

test('pagamento confirmado e pedido liberado: abre a confirmação e limpa a lembrança', async () => {
    savePendingCheckout('AB12CD');
    routes['GET /orders/AB12CD'] = sequence([200, baseOrder('PENDING_PAYMENT')], [200, baseOrder('RECEIVED')]);
    routes['GET /orders/AB12CD/payment'] = [200, payment({ status: 'PAID' })];

    await resumePendingCheckout();
    await tick(2_000);

    assert.ok(visible('step-confirmation'));
    assert.deepEqual(events, ['RECEIVED']);
    assert.equal(loadPendingCheckout(), null);
});

test('pagamento confirmado mas pedido ainda não liberado: não abre a confirmação e orienta o cliente', async () => {
    savePendingCheckout('AB12CD');
    routes['GET /orders/AB12CD'] = [200, baseOrder('PENDING_PAYMENT')];
    routes['GET /orders/AB12CD/payment'] = [200, payment({ status: 'PAID' })];

    await resumePendingCheckout();
    await tick(40_000);

    assert.equal(visible('step-confirmation'), false);
    assert.match(root.textContent, /Recebemos o seu pagamento/);
    assert.deepEqual(events, []);
});

test('pagamento confirmado com o pedido cancelado não é tratado como confirmação', async () => {
    savePendingCheckout('AB12CD');
    routes['GET /orders/AB12CD'] = sequence([200, baseOrder('PENDING_PAYMENT')], [200, baseOrder('CANCELLED')]);
    routes['GET /orders/AB12CD/payment'] = [200, payment({ status: 'PAID' })];

    await resumePendingCheckout();
    await tick(2_000);

    assert.equal(visible('step-confirmation'), false);
    assert.match(root.textContent, /cancelado/);
    assert.deepEqual(events, []);
    assert.equal(loadPendingCheckout(), null);
});

test('pedido já liberado volta direto para a confirmação; entregue ou cancelado só limpa a lembrança', async () => {
    savePendingCheckout('AB12CD');
    routes['GET /orders/AB12CD'] = [200, baseOrder('PREPARING')];
    await resumePendingCheckout();
    assert.ok(visible('step-confirmation'));
    assert.equal(loadPendingCheckout(), null);

    for (const status of ['DELIVERED', 'CANCELLED']) {
        document.getElementById('step-confirmation').classList.add('hidden');
        savePendingCheckout('AB12CD');
        routes['GET /orders/AB12CD'] = [200, baseOrder(status)];
        await resumePendingCheckout();
        assert.equal(visible('step-confirmation'), status === 'DELIVERED' ? true : false, status);
        assert.equal(loadPendingCheckout(), null, status);
    }
});

test('falha de rede ao recuperar mantém a lembrança; pedido inexistente a limpa', async () => {
    savePendingCheckout('AB12CD');
    routes['GET /orders/AB12CD'] = new TypeError('Failed to fetch');
    await resumePendingCheckout();
    assert.equal(loadPendingCheckout(), 'AB12CD');

    routes['GET /orders/AB12CD'] = [404, { message: 'não encontrado' }];
    await resumePendingCheckout();
    assert.equal(loadPendingCheckout(), null);
});

test('sem lembrança guardada nada é consultado e a URL não é tocada', async () => {
    fakeLocation.search = '?status=approved';
    await resumePendingCheckout();
    assert.deepEqual(calls, []);
});
