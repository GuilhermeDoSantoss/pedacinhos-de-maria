import test, { mock, beforeEach, afterEach } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { JSDOM } from 'jsdom';

const html = readFileSync(new URL('../index.html', import.meta.url), 'utf8');
const dom = new JSDOM(html, { url: 'http://localhost/' });
const visited = [];
let reloads = 0;
const fakeLocation = { assign: (url) => visited.push(url), reload: () => { reloads += 1; }, search: '', pathname: '/', hostname: 'localhost' };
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
const pristineBody = dom.window.document.body.innerHTML;

const { initOrderForm, selectMeal, resumePendingCheckout } = await import('../js/modules/orderForm.js');
const { savePendingCheckout, loadPendingCheckout } = await import('../js/utils/pendingCheckout.js');

// 10:00 no horário local: o horário de retirada 12:00 é válido.
const START = new Date(2026, 10, 5, 10, 0, 0).getTime();
const MP_URL = 'https://www.mercadopago.com.br/checkout/v1/redirect?pref_id=123-abc';
const PIX_CODE = '00020101021226950014br.gov.bcb.pix2573api.openpix.com.br/api/testaccount/qr/v1/FICTICIO0000000000000000000000005204000053039865406028.905802BR5914PEDACINHO_TEST6009Sao_Paulo6304ABCD';
const meal = { id: 'm1', name: 'Feijoada', description: '', price: 25, estimatedPrepTimeMinutes: 15, requiresSideDish: false };
const flush = async () => { for (let i = 0; i < 8; i += 1) await new Promise((r) => setImmediate(r)); };
const tick = async (ms) => {
    for (let elapsed = 0; elapsed < ms; elapsed += 1_000) {
        mock.timers.tick(Math.min(1_000, ms - elapsed));
        await flush();
    }
};

let calls;
let bodies;
let availabilityAnswers;
let orderKeys;
let orderAnswers;
let orderLookup;

function installFetch() {
    calls = [];
    bodies = {};
    globalThis.fetch = async (url, options = {}) => {
        const method = options.method ?? 'GET';
        const path = new URL(url).pathname.replace('/api/v1', '');
        const key = `${method} ${path}`;
        calls.push(key);
        if (options.body) bodies[key] = JSON.parse(options.body);
        const json = (status, body) => ({ ok: status < 300, status, headers: { get: () => null }, json: async () => body });
        if (path === '/payments/availability') {
            const answer = availabilityAnswers.length > 1 ? availabilityAnswers.shift() : availabilityAnswers[0];
            if (answer instanceof Error) throw answer;
            if (answer === 'invalid-json') return { ok: true, status: 200, headers: { get: () => null }, json: async () => { throw new SyntaxError('x'); } };
            return json(...answer);
        }
        if (method === 'GET' && /\/(extras|drinks|side-dishes)$/.test(path)) return json(200, []);
        if (key === 'POST /orders') {
            orderKeys.push(options.headers?.['Idempotency-Key'] ?? null);
            const answer = orderAnswers.length > 1 ? orderAnswers.shift() : orderAnswers[0];
            if (answer === 'never') return new Promise(() => {});
            if (answer instanceof Error) throw answer;
            if (Array.isArray(answer)) return json(...answer);
            const online = bodies[key].paymentMode === 'ONLINE';
            return json(201, { orderCode: 'AB12CD', status: online ? 'PENDING_PAYMENT' : 'RECEIVED', customerName: 'Maria Silva',
                mealName: 'Feijoada', totalPrice: 25, paymentMethod: bodies[key].paymentMethod, orderType: 'DINE_IN', items: [] });
        }
        if (key === 'POST /orders/AB12CD/payment' || key === 'GET /orders/AB12CD/payment') {
            return json(200, { paymentId: 'p1', orderCode: 'AB12CD', amount: 25, status: 'PENDING', checkoutUrl: MP_URL,
                copyPaste: PIX_CODE, qrCode: null, reviewRequired: false,
                createdAt: new Date(Date.now()).toISOString(), expiresAt: new Date(Date.now() + 300_000).toISOString() });
        }
        if (key === 'GET /orders/AB12CD') {
            if (orderLookup instanceof Error) throw orderLookup;
            return json(...orderLookup);
        }
        throw new Error(`rota não prevista: ${key}`);
    };
}

beforeEach(() => {
    mock.timers.enable({ apis: ['setTimeout', 'setInterval', 'Date'], now: START });
    localStorage.clear();
    visited.length = 0;
    reloads = 0;
    orderKeys = [];
    orderAnswers = ['ok'];
    orderLookup = [200, { orderCode: 'AB12CD', status: 'PENDING_PAYMENT', paymentMode: 'ONLINE' }];
    document.body.innerHTML = pristineBody;
    availabilityAnswers = [[200, { onlineAvailable: true }]];
    installFetch();
    initOrderForm();
});
afterEach(() => mock.timers.reset());

const $ = (selector) => document.querySelector(selector);
const visible = (selector) => !$(selector).classList.contains('hidden');
const click = async (selector) => { $(selector).click(); await flush(); };
const availabilityCalls = () => calls.filter((c) => c === 'GET /payments/availability').length;

async function reachPaymentStep() {
    selectMeal(meal);
    await flush();
    await click('#extras-continue');
    await click('#drinks-continue');
    $('#input-customer-name').value = 'Maria Silva';
    await click('#name-continue');
    $('#input-pickup-time').value = '12:00';
    await click('#pickup-time-continue');
    document.querySelector('input[name="order-type"][value="DINE_IN"]').checked = true;
    await click('#order-type-continue');
    await flush();
    assert.ok(visible('#step-payment'), 'chegou à escolha de pagamento');
}


const KEY_FORMAT = /^[A-Za-z0-9_-]{16,64}$/;
const orderPosts = () => calls.filter((c) => c === 'POST /orders').length;
const writes = () => calls.filter((c) => !c.startsWith('GET '));
const button = (label) => [...document.querySelectorAll('#step-pix button')].find((b) => b.textContent.includes(label));

async function reachNotesStep(mode = 'online') {
    await reachPaymentStep();
    if (mode === 'online') {
        await click('#payment-mode-online');
    } else {
        await click('#payment-mode-counter');
        document.querySelector('input[name="payment-method"]').checked = true;
        await click('#payment-continue');
    }
    assert.ok(visible('#step-notes'));
}

// ---------------------------------------------------------------- a mesma tentativa nunca vira dois pedidos

test('o pedido é enviado com uma chave de tentativa no formato aceito pelo backend', async () => {
    await reachNotesStep('counter');
    await click('#notes-submit');

    assert.equal(orderPosts(), 1);
    assert.match(orderKeys[0], KEY_FORMAT);
});

test('falha de rede ao enviar: a nova tentativa repete a MESMA chave, então o backend devolve o mesmo pedido', async () => {
    orderAnswers = [new TypeError('Failed to fetch'), 'ok'];
    await reachNotesStep('counter');

    await click('#notes-submit');
    assert.ok(visible('#step-notes'), 'continua no formulário');
    assert.match($('#notes-error').textContent, /tente novamente/i);
    assert.equal($('#notes-submit').disabled, false);

    await click('#notes-submit');
    assert.equal(orderPosts(), 2);
    assert.match(orderKeys[0], KEY_FORMAT);
    assert.equal(orderKeys[1], orderKeys[0]);
    assert.ok(visible('#step-confirmation'));
});

test('envio sem resposta: a espera termina, o botão é liberado e a nova tentativa usa a mesma chave', async () => {
    orderAnswers = ['never', 'ok'];
    await reachNotesStep('online');

    await click('#notes-submit');
    await tick(20_000);
    assert.equal($('#notes-submit').disabled, true, 'ainda dentro do limite: um só envio em andamento');
    await click('#notes-submit');
    assert.equal(orderPosts(), 1);

    await tick(15_000);
    assert.equal($('#notes-submit').disabled, false, 'a espera não é infinita');
    assert.match($('#notes-error').textContent, /tente novamente/i);
    assert.ok(visible('#step-notes'));

    await click('#notes-submit');
    assert.equal(orderPosts(), 2);
    assert.equal(orderKeys[1], orderKeys[0]);
    assert.ok(visible('#step-pix'));
    assert.equal(calls.filter((c) => c === 'POST /orders/AB12CD/payment').length, 1, 'uma única cobrança pedida');
});

test('se o cliente muda o pedido depois da falha, é outra tentativa e a chave muda', async () => {
    orderAnswers = [new TypeError('Failed to fetch'), 'ok'];
    await reachNotesStep('counter');
    await click('#notes-submit');

    $('#input-observation').value = 'Sem cebola';
    await click('#notes-submit');

    assert.equal(orderPosts(), 2);
    assert.match(orderKeys[1], KEY_FORMAT);
    assert.notEqual(orderKeys[1], orderKeys[0]);
});

test('o backend recusa o pedido online por PIX indisponível: a mensagem aparece e nenhuma cobrança é pedida', async () => {
    orderAnswers = [[409, { message: 'O pagamento online está indisponível no momento. Escolha pagar no balcão.' }]];
    await reachNotesStep('online');

    await click('#notes-submit');

    assert.match($('#notes-error').textContent, /indisponível/);
    assert.ok(!visible('#step-pix'));
    assert.ok(!calls.includes('POST /orders/AB12CD/payment'));
    assert.equal(loadPendingCheckout(), null);
});

// ---------------------------------------------------------------- sair do PIX sem ficar preso e sem cancelar nada

async function reachPixStep() {
    await reachNotesStep('online');
    await click('#notes-submit');
    await flush();
    assert.ok(visible('#step-pix'));
    assert.equal(loadPendingCheckout(), 'AB12CD');
}

test('a tela do PIX oferece fazer outro pedido, e o primeiro toque só pergunta', async () => {
    await reachPixStep();
    const before = calls.length;

    button('Fazer outro pedido').click();
    await flush();

    assert.match($('#step-pix').textContent, /AB12CD/);
    assert.match($('#step-pix').textContent, /já pagou/i);
    assert.equal($('#step-pix .pix__code'), null, 'o código sai da tela enquanto o cliente decide');
    assert.equal(calls.length, before, 'perguntar não chama o backend');
    assert.equal(loadPendingCheckout(), 'AB12CD');
    assert.equal(reloads, 0);
});

test('desistir de sair volta ao mesmo PIX só consultando, sem criar outra cobrança', async () => {
    await reachPixStep();
    button('Fazer outro pedido').click();
    await flush();
    const writesBefore = writes().length;

    button('Voltar ao pagamento').click();
    await flush();

    assert.equal($('#step-pix .pix__code').textContent, PIX_CODE);
    assert.equal(writes().length, writesBefore, 'nenhuma escrita: só consulta');
    assert.equal(loadPendingCheckout(), 'AB12CD');
    assert.equal(reloads, 0);
});

test('confirmar a saída esquece o pedido só no aparelho e reabre o cardápio, sem cancelar a cobrança', async () => {
    await reachPixStep();
    button('Fazer outro pedido').click();
    await flush();
    const before = calls.length;

    button('Sair e fazer outro pedido').click();
    await flush();

    assert.equal(loadPendingCheckout(), null);
    assert.equal(reloads, 1);
    assert.equal(calls.length, before, 'nenhuma chamada: nada é cancelado nem criado');
    await tick(30_000);
    assert.equal(calls.length, before, 'a consulta periódica do PIX abandonado parou');
});

test('pedido lembrado que não pode ser recuperado: o cliente também pode sair e pedir de novo', async () => {
    savePendingCheckout('AB12CD');
    orderLookup = new TypeError('Failed to fetch');

    await resumePendingCheckout();
    await flush();
    assert.ok(visible('#step-pix'));
    assert.ok(button('Tentar de novo'));

    button('Fazer outro pedido').click();
    await flush();
    assert.equal(reloads, 0);
    button('Sair e fazer outro pedido').click();
    await flush();

    assert.equal(loadPendingCheckout(), null);
    assert.equal(reloads, 1);
    assert.deepEqual(writes(), []);
});

test('página recarregada com PIX pendente: a saída continua disponível', async () => {
    savePendingCheckout('AB12CD');

    await resumePendingCheckout();
    await flush();

    assert.equal($('#step-pix .pix__code').textContent, PIX_CODE);
    assert.ok(button('Fazer outro pedido'));
    assert.deepEqual(writes(), [], 'retomar só consulta');
});
