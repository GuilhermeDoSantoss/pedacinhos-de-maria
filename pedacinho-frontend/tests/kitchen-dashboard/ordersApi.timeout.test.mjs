/**
 * K3 — limite de tempo das chamadas HTTP da cozinha (ordersApi.js REAL). Timers e fetch falsos; nada acessa a rede.
 */
import test from 'node:test';
import assert from 'node:assert/strict';

globalThis.window = { location: { hostname: 'localhost' } };
const storage = new Map();
globalThis.localStorage = { getItem: (k) => storage.get(k) ?? null, setItem: (k, v) => storage.set(k, v), removeItem: (k) => storage.delete(k) };

const timers = [];
let timerId = 0;
globalThis.setTimeout = (fn, ms) => { const id = ++timerId; timers.push({ id, fn, ms }); return id; };
globalThis.clearTimeout = (id) => { const i = timers.findIndex((t) => t.id === id); if (i >= 0) timers.splice(i, 1); };
const fireTimer = () => timers.shift().fn();
const flush = () => new Promise((resolve) => setImmediate(resolve));

const api = await import('../../kitchen-dashboard/js/api/ordersApi.js');
const { fetchActiveOrders, updateOrderStatus, sendReadyWhatsAppMessage, revokeWhatsAppConsent, REQUEST_TIMEOUTS_MS } = api;
const { saveSession } = await import('../../kitchen-dashboard/js/auth/session.js');
saveSession('jwt-ficticio', 3600);

let requests;
function mockFetch(responder) {
    requests = [];
    globalThis.fetch = (url, options = {}) => {
        requests.push({ url, ...options });
        return responder(url, options);
    };
}
const ok = (body = null, status = 200) => Promise.resolve({ ok: true, status, json: async () => body });
const fail = (status, body = { message: 'erro' }) => Promise.resolve({ ok: false, status, json: async () => body });
/** Nunca responde; rejeita com AbortError quando cancelada, como o fetch real. */
const hang = (url, options) => new Promise((resolve, reject) => {
    options.signal?.addEventListener('abort', () => reject(new DOMException('The operation was aborted.', 'AbortError')));
});

const OPERATIONS = [
    ['fetchActiveOrders', () => fetchActiveOrders(), 'fetchOrders'],
    ['updateOrderStatus', () => updateOrderStatus('PM-AAAA2345', 'PREPARING'), 'updateStatus'],
    ['sendReadyWhatsAppMessage', () => sendReadyWhatsAppMessage('PM-AAAA2345'), 'whatsappNotice'],
    ['revokeWhatsAppConsent', () => revokeWhatsAppConsent('PM-AAAA2345'), 'whatsappOptOut'],
];

test('os limites são finitos, centralizados, e o do aviso de WhatsApp é maior que o tempo que o backend espera a Meta (15 s)', () => {
    for (const [, , key] of OPERATIONS) {
        assert.ok(Number.isFinite(REQUEST_TIMEOUTS_MS[key]) && REQUEST_TIMEOUTS_MS[key] > 0, key);
    }
    assert.ok(REQUEST_TIMEOUTS_MS.whatsappNotice > 15_000);
    assert.throws(() => { REQUEST_TIMEOUTS_MS.fetchOrders = 1; }, TypeError, 'configuração imutável');
});

test('GET bem-sucedido: devolve a lista, envia o sinal de cancelamento e não deixa timer pendente', async () => {
    mockFetch(() => ok([{ orderCode: 'PM-AAAA2345' }]));

    assert.deepEqual(await fetchActiveOrders(), [{ orderCode: 'PM-AAAA2345' }]);
    assert.equal(requests.length, 1);
    assert.equal(requests[0].signal.aborted, false);
    assert.equal(requests[0].headers.Authorization, 'Bearer jwt-ficticio');
    assert.equal(timers.length, 0);
});

for (const [name, call, key] of OPERATIONS) {
    test(`${name}: sem resposta, expira no limite configurado, cancela a requisição e não repete`, async () => {
        mockFetch(hang);
        let outcome;
        const pending = call().then(() => { outcome = 'ok'; }, (error) => { outcome = error; });
        await flush();

        assert.equal(outcome, undefined, 'ainda aguardando');
        assert.equal(timers.length, 1);
        assert.equal(timers[0].ms, REQUEST_TIMEOUTS_MS[key]);

        fireTimer();
        await pending;
        await flush();

        assert.equal(outcome.timeout, true, 'erro de tempo esgotado identificável');
        assert.equal(outcome.status, undefined, 'sem status HTTP: o resultado é indeterminado, não é 401 nem outro código');
        assert.equal(requests[0].signal.aborted, true, 'requisição cancelada');
        assert.equal(requests.length, 1, 'nenhuma repetição automática');
        assert.equal(timers.length, 0);
        assert.doesNotMatch(outcome.message, /localhost|8080|jwt|Bearer|PM-AAAA2345/, 'mensagem sem detalhes internos');
    });
}

test('resposta que chega depois do limite é descartada, mesmo se a rede ignorar o cancelamento', async () => {
    let release;
    mockFetch(() => new Promise((resolve) => { release = () => resolve({ ok: true, status: 200, json: async () => [{ orderCode: 'PM-ATRASADO' }] }); }));
    let outcome;
    const pending = fetchActiveOrders().then((value) => { outcome = value; }, (error) => { outcome = error; });
    await flush();

    fireTimer();
    await pending;
    assert.equal(outcome.timeout, true);

    release();
    await flush();
    assert.equal(outcome.timeout, true, 'a resposta atrasada não muda o resultado');
    assert.equal(timers.length, 0);
});

test('corpo que não termina de chegar também expira', async () => {
    mockFetch((url, options) => Promise.resolve({ ok: true, status: 200, json: () => hang(url, options) }));
    let outcome;
    const pending = fetchActiveOrders().then(() => {}, (error) => { outcome = error; });
    await flush();
    fireTimer();
    await pending;

    assert.equal(outcome.timeout, true);
});

test('erro de rede: chega sem .status e sem marca de tempo esgotado; o timer é limpo', async () => {
    for (const [name, call] of OPERATIONS) {
        mockFetch(() => Promise.reject(new TypeError('Failed to fetch')));
        await assert.rejects(call(), (error) => error.status === undefined && error.timeout !== true, name);
        assert.equal(timers.length, 0, name);
        assert.equal(requests.length, 1, name);
    }
});

test('falha HTTP: o status é preservado (401, 403, 404, 409, 428, 500, 503) e o timer é limpo', async () => {
    for (const status of [401, 403, 404, 409, 428, 500, 503]) {
        for (const [name, call] of OPERATIONS) {
            mockFetch(() => fail(status));
            await assert.rejects(call(), (error) => error.status === status && error.timeout !== true, `${name} ${status}`);
            assert.equal(timers.length, 0);
            assert.equal(requests.length, 1);
        }
    }
});

test('PATCH bem-sucedido: devolve o pedido persistido, um único envio, sem timer pendente', async () => {
    mockFetch(() => ok({ orderCode: 'PM-AAAA2345', status: 'PREPARING' }));

    assert.deepEqual(await updateOrderStatus('PM-AAAA2345', 'PREPARING'), { orderCode: 'PM-AAAA2345', status: 'PREPARING' });
    assert.equal(requests.length, 1);
    assert.equal(requests[0].method, 'PATCH');
    assert.equal(requests[0].body, JSON.stringify({ newStatus: 'PREPARING' }));
    assert.equal(timers.length, 0);
});

test('aviso e recusa de WhatsApp com 2xx: resolvem sem ler o corpo e sem timer pendente', async () => {
    let bodyRead = 0;
    mockFetch(() => Promise.resolve({ ok: true, status: 204, json: async () => { bodyRead += 1; return null; } }));

    await sendReadyWhatsAppMessage('PM-AAAA2345');
    await revokeWhatsAppConsent('PM-AAAA2345');

    assert.equal(bodyRead, 0);
    assert.equal(timers.length, 0);
});

test('código inválido na recusa continua sendo recusado sem requisição e sem timer', async () => {
    mockFetch(() => ok());
    await assert.rejects(revokeWhatsAppConsent('  '), (error) => error.invalidOrderCode === true);
    assert.equal(requests.length, 0);
    assert.equal(timers.length, 0);
});
