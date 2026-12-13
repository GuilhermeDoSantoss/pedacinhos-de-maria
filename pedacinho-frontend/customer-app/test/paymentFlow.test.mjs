import test, { mock, beforeEach, afterEach } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { JSDOM } from 'jsdom';

const html = readFileSync(new URL('../index.html', import.meta.url), 'utf8');
const dom = new JSDOM(html, { url: 'http://localhost/' });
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
const pristineBody = dom.window.document.body.innerHTML;

const { initOrderForm, selectMeal } = await import('../js/modules/orderForm.js');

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
let initialized = false;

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
            const online = bodies[key].paymentMode === 'ONLINE';
            return json(201, { orderCode: 'AB12CD', status: online ? 'PENDING_PAYMENT' : 'RECEIVED', customerName: 'Maria Silva',
                mealName: 'Feijoada', totalPrice: 25, paymentMethod: bodies[key].paymentMethod, orderType: 'DINE_IN', items: [] });
        }
        if (key === 'POST /orders/AB12CD/payment' || key === 'GET /orders/AB12CD/payment') {
            return json(200, { paymentId: 'p1', orderCode: 'AB12CD', amount: 25, status: 'PENDING', checkoutUrl: MP_URL,
                copyPaste: PIX_CODE, qrCode: null, reviewRequired: false,
                createdAt: new Date(Date.now()).toISOString(), expiresAt: new Date(Date.now() + 300_000).toISOString() });
        }
        throw new Error(`rota não prevista: ${key}`);
    };
}

beforeEach(() => {
    mock.timers.enable({ apis: ['setTimeout', 'setInterval', 'Date'], now: START });
    localStorage.clear();
    visited.length = 0;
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

// ---------------------------------------------------------------- disponível

test('PIX disponível: a opção aparece habilitada e o pedido online mostra o Copia e Cola na própria página', async () => {
    await reachPaymentStep();
    assert.equal($('#payment-mode-online').disabled, false);
    assert.ok(!visible('#payment-online-note'));

    await click('#payment-mode-online');
    assert.ok(visible('#step-notes'));
    await click('#notes-submit');
    await flush();

    assert.equal(bodies['POST /orders'].paymentMode, 'ONLINE');
    assert.ok(calls.includes('POST /orders/AB12CD/payment'));
    assert.ok(visible('#step-pix'));
    assert.equal(document.querySelector('#step-pix input'), null, 'nenhum campo de e-mail');
    assert.equal($('#step-pix .pix__code').textContent, PIX_CODE);
    await tick(20_000);
    assert.deepEqual(visited, [], 'o checkoutUrl devolvido pelo backend nunca é aberto');
    assert.doesNotMatch(document.body.textContent, /Mercado Pago/);
    assert.equal(availabilityCalls(), 1, 'uma única consulta para a tela, o clique e o envio');
});

// ---------------------------------------------------------------- indisponível

test('PIX indisponível: não é oferecido, o aviso é simples e o balcão continua funcionando', async () => {
    availabilityAnswers = [[200, { onlineAvailable: false }]];
    await reachPaymentStep();

    assert.equal($('#payment-mode-online').disabled, true);
    assert.equal($('#payment-mode-online').getAttribute('aria-disabled'), 'true');
    assert.ok(visible('#payment-online-note'));
    assert.match($('#payment-online-note').textContent, /indisponível/);
    assert.equal($('#payment-mode-counter').disabled, false);

    await click('#payment-mode-online');
    assert.ok(visible('#step-payment'), 'clicar no botão desabilitado não avança');

    await click('#payment-mode-counter');
    assert.ok(visible('#payment-counter-view'));
    document.querySelector('input[name="payment-method"]').checked = true;
    await click('#payment-continue');
    assert.ok(visible('#step-notes'));
    await click('#notes-submit');
    await flush();

    assert.equal(bodies['POST /orders'].paymentMode, 'AT_COUNTER');
    assert.ok(!calls.some((c) => c.includes('/payment') && c !== 'GET /payments/availability'), 'nenhuma cobrança foi pedida');
    assert.ok(visible('#step-confirmation'));
});

test('consulta falha ou volta inválida: o PIX fica desligado com uma mensagem simples e o balcão segue acessível', async () => {
    const failures = [
        new TypeError('Failed to fetch'), [500, { message: 'erro' }], [404, {}], [200, {}], [200, null],
        [200, { onlineAvailable: 'true' }], 'invalid-json',
    ];
    for (const failure of failures) {
        document.body.innerHTML = pristineBody;
        availabilityAnswers = [failure];
        installFetch();
        initOrderForm();
        mock.timers.tick(60_000);
        await reachPaymentStep();

        assert.equal($('#payment-mode-online').disabled, true, String(failure));
        assert.match($('#payment-online-note').textContent, /Não foi possível verificar/);
        assert.equal($('#payment-mode-counter').disabled, false);
        assert.equal(calls.includes('POST /orders'), false);
    }
});

// ---------------------------------------------------------------- revalidação

test('PIX que ficou indisponível depois da escolha: nenhum pedido aguardando pagamento é criado', async () => {
    availabilityAnswers = [[200, { onlineAvailable: true }], [200, { onlineAvailable: false }]];
    await reachPaymentStep();
    await click('#payment-mode-online');
    assert.ok(visible('#step-notes'));

    await tick(31_000);
    await click('#notes-submit');
    await flush();

    assert.equal(calls.includes('POST /orders'), false, 'o pedido não foi criado');
    assert.ok(visible('#step-payment'));
    assert.match($('#payment-error').textContent, /não está disponível/);
    assert.equal($('#payment-mode-online').disabled, true);
    assert.equal($('#payment-mode-counter').disabled, false);
    assert.equal(availabilityCalls(), 2);
});

test('dentro dos 30 segundos não há consultas repetidas; passado esse tempo, volta a consultar', async () => {
    await reachPaymentStep();
    await click('#payment-back');
    await click('#order-type-continue');
    assert.ok(visible('#step-payment'));
    assert.equal(availabilityCalls(), 1);

    await click('#payment-back');
    await tick(31_000);
    await click('#order-type-continue');
    await flush();
    assert.equal(availabilityCalls(), 2);
});

test('depois de uma falha, voltar à tela de pagamento tenta de novo e reabre o PIX quando o backend responde', async () => {
    availabilityAnswers = [new TypeError('offline'), [200, { onlineAvailable: true }]];
    await reachPaymentStep();
    assert.equal($('#payment-mode-online').disabled, true);

    await click('#payment-back');
    await tick(6_000);
    await click('#order-type-continue');
    await flush();

    assert.equal($('#payment-mode-online').disabled, false);
    assert.ok(!visible('#payment-online-note'));
});

test('pedido presencial nunca consulta nem depende da disponibilidade do PIX no envio', async () => {
    availabilityAnswers = [[500, {}]];
    await reachPaymentStep();
    const before = availabilityCalls();
    await click('#payment-mode-counter');
    document.querySelector('input[name="payment-method"]').checked = true;
    await click('#payment-continue');
    await click('#notes-submit');
    await flush();

    assert.equal(availabilityCalls(), before);
    assert.equal(bodies['POST /orders'].paymentMode, 'AT_COUNTER');
});

test('a opção de PIX online nasce desabilitada, antes de qualquer verificação', () => {
    assert.equal($('#payment-mode-online').disabled, true);
    assert.equal($('#payment-mode-online').getAttribute('aria-disabled'), 'true');
    assert.equal($('#payment-mode-counter').disabled, false);
});
