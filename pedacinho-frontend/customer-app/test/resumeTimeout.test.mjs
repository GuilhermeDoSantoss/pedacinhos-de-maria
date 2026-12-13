// Retomada do pedido ao recarregar a página: a consulta do pedido tem tempo limite, e uma consulta que não
// respondeu nunca apaga a lembrança, nunca cria pedido nem PIX, e sempre deixa uma nova tentativa manual.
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
dom.window.scrollTo = () => {};

const { resumePixPayment } = await import('../js/components/pixPayment.js');
const { resumePendingCheckout } = await import('../js/modules/orderForm.js');
const { savePendingCheckout, loadPendingCheckout } = await import('../js/utils/pendingCheckout.js');
const { fetchOrder, RequestTimeoutError } = await import('../js/api/orderApi.js');

const START = Date.parse('2026-11-05T12:00:00Z');
const ORDER_TIMEOUT_MS = 15_000;
// Código fictício no formato do BR Code (começa com 000201); não é pagável.
const PIX_CODE = '00020101021226950014br.gov.bcb.pix2573api.openpix.com.br/api/testaccount/qr/v1/FICTICIO0000000000000000000000005204000053039865406028.905802BR5914PEDACINHO_TEST6009Sao_Paulo6304ABCD';
const ORDER = 'GET /orders/AB12CD';
const PAYMENT = 'GET /orders/AB12CD/payment';
const orderBody = (status) => ({
    orderCode: 'AB12CD', status, paymentMode: 'ONLINE', customerName: 'Maria Ficticia', mealName: 'Feijoada',
    totalPrice: 28.9, paymentMethod: 'PIX', orderType: 'DINE_IN', items: [],
});
const payment = (over = {}) => ({
    paymentId: 'p1', orderCode: 'AB12CD', amount: 28.9, status: 'PENDING', qrCode: null, copyPaste: PIX_CODE,
    checkoutUrl: null, reviewRequired: false,
    createdAt: new Date(Date.now()).toISOString(), expiresAt: new Date(Date.now() + 300_000).toISOString(), ...over,
});
const never = () => new Promise(() => {});
const deferred = () => { let release; const promise = new Promise((r) => { release = r; }); return { promise, release }; };
const sequence = (...items) => () => { const next = items.length > 1 ? items.shift() : items[0]; return typeof next === 'function' ? next() : next; };

const flush = async () => { for (let i = 0; i < 6; i += 1) await new Promise((r) => setImmediate(r)); };
const tick = async (ms) => {
    for (let elapsed = 0; elapsed < ms; elapsed += 500) {
        mock.timers.tick(Math.min(500, ms - elapsed));
        await flush();
    }
};

let calls;
let signals;
let routes;
let root;
let logged;
const consoleBackup = {};
beforeEach(() => {
    mock.timers.enable({ apis: ['setTimeout', 'setInterval', 'Date'], now: START });
    localStorage.clear();
    visited.length = 0;
    document.body.innerHTML = `
        <section id="step-menu" class="step"></section>
        <section id="step-pix" class="step hidden"></section>
        <section id="step-confirmation" class="step hidden"></section>`;
    root = document.getElementById('step-pix');
    calls = [];
    signals = [];
    routes = {};
    globalThis.fetch = async (url, options = {}) => {
        const key = `${options.method ?? 'GET'} ${new URL(url).pathname.replace('/api/v1', '')}`;
        calls.push(key);
        signals.push(options.signal);
        const handler = routes[key];
        if (!handler) throw new Error(`rota não prevista: ${key}`);
        const out = await (typeof handler === 'function' ? handler() : handler);
        if (out instanceof Error) throw out;
        const [status, body] = out;
        return { ok: status < 300, status, json: async () => body };
    };
    logged = [];
    for (const level of ['log', 'info', 'warn', 'error']) {
        consoleBackup[level] = console[level];
        console[level] = (...args) => logged.push(args.map(String).join(' '));
    }
});
afterEach(async () => {
    // Encerra a tela com os timers simulados ainda ativos (ver paymentTimeout.test.mjs).
    globalThis.fetch = async () => { throw new TypeError('fim do teste'); };
    resumePixPayment(root, { orderCode: 'AB12CD' }, () => {});
    await flush();
    Object.assign(console, consoleBackup);
    mock.timers.reset();
});

const visible = (id) => !document.getElementById(id).classList.contains('hidden');
const button = (label) => [...root.querySelectorAll('button')].find((b) => b.textContent.includes(label));
const created = () => calls.filter((c) => c.startsWith('POST'));

test('fetchOrder devolve o pedido normalmente e não deixa cancelamento para trás', async () => {
    routes[ORDER] = [200, orderBody('PENDING_PAYMENT')];

    assert.equal((await fetchOrder('AB12CD')).status, 'PENDING_PAYMENT');
    await tick(60_000);

    assert.equal(signals[0].aborted, false);
});

test('fetchOrder sem resposta termina no limite com o erro de tempo esgotado e cancela a requisição', async () => {
    routes[ORDER] = never;
    let outcome;
    fetchOrder('AB12CD').catch((err) => { outcome = err; });

    await tick(ORDER_TIMEOUT_MS - 500);
    assert.equal(outcome, undefined);
    await tick(500);

    assert.ok(outcome instanceof RequestTimeoutError);
    assert.ok(signals[0].aborted);
});

test('retomada com o pedido lento, mas dentro do limite, volta ao PIX sem criar nada', async () => {
    const slow = deferred();
    savePendingCheckout('AB12CD');
    routes[ORDER] = () => slow.promise;
    routes[PAYMENT] = [200, payment()];

    resumePendingCheckout();
    await tick(ORDER_TIMEOUT_MS - 1_000);
    assert.ok(visible('step-menu'), 'enquanto consulta, o cardápio continua na tela');
    slow.release([200, orderBody('PENDING_PAYMENT')]);
    await flush();

    assert.ok(visible('step-pix'));
    assert.equal(root.querySelector('.pix__code').textContent, PIX_CODE);
    assert.deepEqual(created(), []);
});

test('retomada sem resposta: termina no limite, mantém o pedido lembrado e oferece tentar de novo', async () => {
    savePendingCheckout('AB12CD');
    routes[ORDER] = never;

    resumePendingCheckout();
    await tick(ORDER_TIMEOUT_MS);

    assert.ok(visible('step-pix'));
    assert.match(root.textContent, /Não conseguimos recuperar o seu pedido agora\./);
    assert.doesNotMatch(root.textContent, /cancelad|falhou|expirou/i, 'nada é presumido sobre o pedido ou o pagamento');
    assert.ok(button('Tentar de novo'));
    assert.equal(loadPendingCheckout(), 'AB12CD');

    await tick(120_000);
    assert.deepEqual(calls, [ORDER], 'uma única consulta: nenhum pedido, nenhum PIX e nenhuma repetição automática');
    assert.deepEqual(visited, []);
    assert.ok(!logged.some((line) => line.includes('AB12CD') || line.includes('Maria')), 'nada do pedido nos logs');
});

test('a nova tentativa manual recupera o mesmo pedido e o mesmo PIX, com uma requisição por clique', async () => {
    savePendingCheckout('AB12CD');
    routes[ORDER] = sequence(never, [200, orderBody('PENDING_PAYMENT')]);
    routes[PAYMENT] = [200, payment()];

    resumePendingCheckout();
    await tick(ORDER_TIMEOUT_MS);
    const retry = button('Tentar de novo');
    retry.click();
    retry.click();
    await flush();

    assert.equal(root.querySelector('.pix__code').textContent, PIX_CODE);
    assert.equal(calls.filter((c) => c === ORDER).length, 2, 'a consulta inicial e uma única nova tentativa');
    assert.deepEqual(created(), []);
    assert.equal(loadPendingCheckout(), 'AB12CD');
});

test('falha de rede na retomada mostra o mesmo aviso; se o pedido não existe mais, volta ao cardápio', async () => {
    savePendingCheckout('AB12CD');
    routes[ORDER] = sequence(new TypeError('Failed to fetch'), [404, { message: 'não encontrado' }]);

    await resumePendingCheckout();
    assert.match(root.textContent, /Não conseguimos recuperar o seu pedido agora\./);
    assert.equal(loadPendingCheckout(), 'AB12CD');

    button('Tentar de novo').click();
    await flush();
    assert.equal(loadPendingCheckout(), null);
    assert.ok(visible('step-menu'));
    assert.equal(visible('step-pix'), false);
});

test('depois do pagamento confirmado, a leitura do pedido sem resposta não trava a tela para sempre', async () => {
    savePendingCheckout('AB12CD');
    routes[ORDER] = sequence([200, orderBody('PENDING_PAYMENT')], never);
    routes[PAYMENT] = [200, payment({ status: 'PAID' })];

    resumePendingCheckout();
    await tick(11 * ORDER_TIMEOUT_MS + 10 * 2_000 + 1_000);

    assert.match(root.textContent, /Recebemos o seu pagamento/);
    assert.equal(visible('step-confirmation'), false, 'sem o pedido liberado não há confirmação');
    assert.deepEqual(created(), []);
});
