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

// ------------------------------------------------------------------ fluxos de consentimento

async function reachOrderTypeStep() {
    selectMeal(meal);
    await flush();
    await click('#extras-continue');
    await click('#drinks-continue');
    $('#input-customer-name').value = 'Maria Silva';
    await click('#name-continue');
    $('#input-pickup-time').value = '12:00';
    await click('#pickup-time-continue');
}

async function chooseOrderType(type) {
    document.querySelector(`input[name="order-type"][value="${type}"]`).checked = true;
    await click('#order-type-continue');
    await flush();
}

/** Takeaway até o envio, pagando no balcão. `consent` = estado da caixa ao clicar em Continuar. */
async function submitTakeaway({ consent, goBackFirst = false }) {
    await reachOrderTypeStep();
    await chooseOrderType('TAKEAWAY');
    assert.ok(visible('#step-phone'), 'chegou ao passo do telefone');
    $('#input-phone-number').value = '(21) 99999-8888';
    $('#input-whatsapp-consent').checked = consent;
    if (goBackFirst) {
        await click('#phone-continue');
        await click('#cutlery-back');
        assert.equal($('#input-whatsapp-consent').checked, consent, 'a escolha do próprio cliente é mantida ao voltar');
        await click('#phone-continue');
    } else {
        await click('#phone-continue');
    }
    document.querySelector('input[name="disposable-cutlery"][value="yes"]').checked = true;
    await click('#cutlery-continue');
    await click('#payment-mode-counter');
    document.querySelector('input[name="payment-method"]').checked = true;
    await click('#payment-continue');
    await click('#notes-submit');
    await flush();
}

const orderBody = () => bodies['POST /orders'];

test('o checkbox nasce desmarcado ao chegar ao passo do telefone', async () => {
    await reachOrderTypeStep();
    await chooseOrderType('TAKEAWAY');

    assert.equal($('#input-whatsapp-consent').checked, false);
    assert.equal($('#input-whatsapp-consent').hasAttribute('checked'), false);
    assert.equal($('#input-whatsapp-consent').type, 'checkbox');
});

test('marcado: o pedido leva o consentimento explícito e a versão do texto exibido', async () => {
    await submitTakeaway({ consent: true });

    assert.equal(orderBody().whatsappOptIn, true);
    assert.equal(orderBody().whatsappConsentTextVersion, 'v1');
    assert.equal(orderBody().phoneNumber, '21999998888');
    assert.ok(visible('#step-confirmation'));
});

test('desmarcado: o pedido é feito normalmente e o backend recebe "não autorizou"', async () => {
    await submitTakeaway({ consent: false });

    assert.equal(orderBody().whatsappOptIn, false);
    assert.equal(orderBody().whatsappConsentTextVersion, null);
    assert.equal(orderBody().phoneNumber, '21999998888', 'o telefone continua sendo enviado para o balcão');
    assert.ok(visible('#step-confirmation'), 'recusar o aviso não impede o pedido');
});

test('preencher o telefone sem marcar a caixa nunca autoriza', async () => {
    await submitTakeaway({ consent: false });

    assert.notEqual(orderBody().whatsappOptIn, true);
});

test('voltar e avançar mantém só a escolha que o cliente fez, sem marcar sozinho', async () => {
    await submitTakeaway({ consent: false, goBackFirst: true });
    assert.equal(orderBody().whatsappOptIn, false);
});

test('marcar, voltar e escolher "comer no local" descarta a autorização', async () => {
    await reachOrderTypeStep();
    await chooseOrderType('TAKEAWAY');
    $('#input-phone-number').value = '(21) 99999-8888';
    $('#input-whatsapp-consent').checked = true;
    await click('#phone-continue');
    await click('#cutlery-back');
    await click('#phone-back');
    await chooseOrderType('DINE_IN');
    await click('#payment-mode-counter');
    document.querySelector('input[name="payment-method"]').checked = true;
    await click('#payment-continue');
    await click('#notes-submit');
    await flush();

    assert.equal(orderBody().whatsappOptIn, false);
    assert.equal(orderBody().whatsappConsentTextVersion, null);
    assert.equal(orderBody().phoneNumber, null);
});

test('trocar para "comer no local" e voltar para "viagem" não deixa a caixa marcada sozinha', async () => {
    await reachOrderTypeStep();
    await chooseOrderType('TAKEAWAY');
    $('#input-phone-number').value = '(21) 99999-8888';
    $('#input-whatsapp-consent').checked = true;
    await click('#phone-continue');
    await click('#cutlery-back');
    await click('#phone-back');
    await chooseOrderType('DINE_IN');
    await click('#payment-back');
    await chooseOrderType('TAKEAWAY');

    assert.ok(visible('#step-phone'));
    assert.equal($('#input-whatsapp-consent').checked, false, 'uma autorização antiga não é reaproveitada');
});

test('pedido para comer no local nunca leva consentimento', async () => {
    await reachOrderTypeStep();
    await chooseOrderType('DINE_IN');
    await click('#payment-mode-counter');
    document.querySelector('input[name="payment-method"]').checked = true;
    await click('#payment-continue');
    await click('#notes-submit');
    await flush();

    assert.equal(orderBody().orderType, 'DINE_IN');
    assert.equal(orderBody().whatsappOptIn, false);
    assert.equal(orderBody().whatsappConsentTextVersion, null);
});

test('o pagamento online não é afetado pela escolha do aviso por WhatsApp', async () => {
    await reachOrderTypeStep();
    await chooseOrderType('TAKEAWAY');
    $('#input-phone-number').value = '(21) 99999-8888';
    $('#input-whatsapp-consent').checked = true;
    await click('#phone-continue');
    document.querySelector('input[name="disposable-cutlery"][value="no"]').checked = true;
    await click('#cutlery-continue');
    await click('#payment-mode-online');
    await click('#notes-submit');
    await flush();

    assert.equal(orderBody().paymentMode, 'ONLINE');
    assert.equal(orderBody().paymentMethod, 'PIX');
    assert.equal(orderBody().whatsappOptIn, true);
    assert.ok(calls.includes('POST /orders/AB12CD/payment'), 'a cobrança segue o fluxo normal');
    assert.equal($('#step-pix .pix__code').textContent, PIX_CODE);
    assert.deepEqual(visited, []);
});

test('o payload anterior continua completo: só dois campos foram acrescentados', async () => {
    await submitTakeaway({ consent: true });

    const keys = Object.keys(orderBody()).sort();
    assert.deepEqual(keys, ['customerName', 'drinkIds', 'extraIds', 'mealId', 'needsDisposableCutlery', 'observation',
        'orderType', 'paymentMethod', 'paymentMode', 'phoneNumber', 'pickupTime', 'sideDishId',
        'whatsappConsentTextVersion', 'whatsappOptIn'].sort());
});

test('nenhum login, e-mail ou cadastro é exigido, e nada de consentimento fica no navegador', async () => {
    await submitTakeaway({ consent: true });

    assert.ok(!('email' in orderBody()));
    for (const store of [localStorage, window.sessionStorage]) {
        for (let i = 0; i < store.length; i += 1) {
            assert.doesNotMatch(store.key(i), /consent|whatsapp|optin/i, `chave persistida: ${store.key(i)}`);
            assert.doesNotMatch(String(store.getItem(store.key(i))), /whatsappOptIn|consent/i);
        }
    }
    assert.equal(document.querySelectorAll('input[type="email"], input[type="password"]').length, 0);
});

// ------------------------------------------------------------------ envio duplicado

test('dois cliques em "Fazer Pedido" durante a revalidação do PIX criam um único pedido', async () => {
    await reachOrderTypeStep();
    await chooseOrderType('DINE_IN');
    await click('#payment-mode-online');
    await tick(31_000); // a disponibilidade em cache expira: o envio volta a consultar o backend antes de criar

    $('#notes-submit').click();
    $('#notes-submit').click();
    await flush();

    assert.equal(calls.filter((c) => c === 'POST /orders').length, 1);
    assert.equal(calls.filter((c) => c === 'POST /orders/AB12CD/payment').length, 1);
});

test('o botão fica desabilitado desde o clique e volta a funcionar depois de uma recusa', async () => {
    await reachOrderTypeStep();
    await chooseOrderType('DINE_IN');
    await click('#payment-mode-online');
    await tick(31_000);
    availabilityAnswers = [[200, { onlineAvailable: false }]];

    $('#notes-submit').click();
    assert.equal($('#notes-submit').disabled, true);
    await flush();

    assert.equal(calls.filter((c) => c === 'POST /orders').length, 0);
    assert.equal($('#notes-submit').disabled, false);
});
