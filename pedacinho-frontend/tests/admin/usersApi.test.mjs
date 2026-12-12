/**
 * A1 — chamadas administrativas (usersApi.js REAL): limite de tempo, cancelamento, erros identificáveis e
 * nenhuma repetição automática. Timers e fetch falsos; nada acessa a rede.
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
const flush = () => new Promise((resolve) => setImmediate(resolve));

const { fetchUsers, approveUser, rejectUser, AdminApiError, REQUEST_TIMEOUTS_MS } = await import('../../admin/js/usersApi.js');
const { saveSession } = await import('../../admin/js/session.js');
saveSession('jwt-ficticio', 3600);

let requests;
function mockFetch(responder) {
    requests = [];
    globalThis.fetch = (url, options = {}) => { requests.push({ url: String(url), ...options }); return responder(url, options); };
}
const ok = (body) => Promise.resolve({ ok: true, status: 200, json: async () => body });
const fail = (status, body = { message: 'detalhe do servidor' }) => Promise.resolve({ ok: false, status, json: async () => body });
const hang = (url, options) => new Promise((resolve, reject) => {
    options.signal?.addEventListener('abort', () => reject(new DOMException('The operation was aborted.', 'AbortError')));
});

const OPERATIONS = [
    ['fetchUsers', () => fetchUsers('PENDING'), 'listUsers', 'GET'],
    ['approveUser', () => approveUser('user-1'), 'userAction', 'PATCH'],
    ['rejectUser', () => rejectUser('user-1'), 'userAction', 'PATCH'],
];

test('os limites são finitos, centralizados e imutáveis', () => {
    for (const key of ['listUsers', 'userAction']) assert.ok(Number.isFinite(REQUEST_TIMEOUTS_MS[key]) && REQUEST_TIMEOUTS_MS[key] > 0);
    assert.throws(() => { REQUEST_TIMEOUTS_MS.listUsers = 1; }, TypeError);
});

test('sucesso: contrato HTTP preservado (URL, método, token), sinal de cancelamento enviado, nenhum timer pendente', async () => {
    mockFetch(() => ok([{ id: 'user-1' }]));
    assert.deepEqual(await fetchUsers('PENDING'), [{ id: 'user-1' }]);
    assert.equal(requests[0].url, 'http://localhost:8080/api/v1/admin/users?status=PENDING');
    await fetchUsers(null);
    assert.equal(requests[1].url, 'http://localhost:8080/api/v1/admin/users');

    mockFetch(() => ok({ id: 'user 1', status: 'APPROVED' }));
    await approveUser('user 1');
    await rejectUser('user 1');
    assert.deepEqual(requests.map((r) => `${r.method} ${r.url}`), [
        'PATCH http://localhost:8080/api/v1/admin/users/user%201/approve',
        'PATCH http://localhost:8080/api/v1/admin/users/user%201/reject']);
    for (const request of requests) {
        assert.equal(request.headers.Authorization, 'Bearer jwt-ficticio');
        assert.equal(request.signal.aborted, false);
    }
    assert.equal(timers.length, 0);
});

for (const [name, call, key] of OPERATIONS) {
    test(`${name}: sem resposta, expira no limite, cancela a requisição e não repete`, async () => {
        mockFetch(hang);
        let outcome;
        const pending = call().then(() => { outcome = 'ok'; }, (error) => { outcome = error; });
        await flush();
        assert.equal(outcome, undefined);
        assert.equal(timers.length, 1);
        assert.equal(timers[0].ms, REQUEST_TIMEOUTS_MS[key]);

        timers.shift().fn();
        await pending;
        await flush();

        assert.ok(outcome instanceof AdminApiError);
        assert.equal(outcome.timeout, true);
        assert.equal(outcome.status, 0, 'sem status HTTP: resultado indeterminado, nunca 401');
        assert.equal(requests[0].signal.aborted, true);
        assert.equal(requests.length, 1, 'nenhuma repetição automática');
        assert.equal(timers.length, 0);
        assert.doesNotMatch(outcome.message, /localhost|8080|jwt|Bearer|user-1/);
    });
}

test('resposta que chega depois do limite é descartada; corpo que não termina também expira', async () => {
    let release;
    mockFetch(() => new Promise((resolve) => { release = () => resolve({ ok: true, status: 200, json: async () => [{ id: 'atrasado' }] }); }));
    let outcome;
    const pending = fetchUsers(null).then((value) => { outcome = value; }, (error) => { outcome = error; });
    await flush();
    timers.shift().fn();
    await pending;
    release();
    await flush();
    assert.equal(outcome.timeout, true);

    mockFetch((url, options) => Promise.resolve({ ok: true, status: 200, json: () => hang(url, options) }));
    const slowBody = approveUser('user-1').then(() => 'ok', (error) => error);
    await flush();
    timers.shift().fn();
    assert.equal((await slowBody).timeout, true);
    assert.equal(timers.length, 0);
});

test('erro de rede: AdminApiError com status 0, sem marca de tempo esgotado e sem o texto do navegador', async () => {
    for (const [name, call] of OPERATIONS) {
        mockFetch(() => Promise.reject(new TypeError('Failed to fetch')));
        await assert.rejects(call(), (error) => error instanceof AdminApiError && error.status === 0 && error.timeout !== true
            && !/Failed to fetch/.test(error.message), name);
        assert.equal(timers.length, 0, name);
        assert.equal(requests.length, 1, name);
    }
});

test('falha HTTP: status preservado (400, 401, 403, 404, 409, 500, 503), um único envio, timer limpo', async () => {
    for (const status of [400, 401, 403, 404, 409, 500, 503]) {
        for (const [name, call] of OPERATIONS) {
            mockFetch(() => fail(status));
            await assert.rejects(call(), (error) => error instanceof AdminApiError && error.status === status && error.timeout !== true, `${name} ${status}`);
            assert.equal(timers.length, 0);
            assert.equal(requests.length, 1);
        }
    }
});
