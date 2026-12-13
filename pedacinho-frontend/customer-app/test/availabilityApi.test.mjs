import test, { mock, afterEach } from 'node:test';
import assert from 'node:assert/strict';

globalThis.window = { location: { hostname: 'localhost' } };
const { fetchPaymentAvailability } = await import('../js/api/orderApi.js');

afterEach(() => mock.timers.reset());

const reply = (status, body, { jsonThrows = false } = {}) => async (url, options) => ({
    ok: status >= 200 && status < 300,
    status,
    headers: { get: () => null },
    json: async () => { if (jsonThrows) throw new SyntaxError('x'); return body; },
});

test('só "available" quando 200 com onlineAvailable exatamente true', async () => {
    globalThis.fetch = reply(200, { onlineAvailable: true });
    assert.equal(await fetchPaymentAvailability(), 'available');
});

test('onlineAvailable false é "unavailable"', async () => {
    globalThis.fetch = reply(200, { onlineAvailable: false });
    assert.equal(await fetchPaymentAvailability(), 'unavailable');
});

test('qualquer outra resposta é "unknown" e nunca habilita o PIX', async () => {
    const cases = [
        reply(200, {}), reply(200, null), reply(200, []), reply(200, 'true'), reply(200, { onlineAvailable: 'true' }),
        reply(200, { onlineAvailable: 1 }), reply(200, { onlineAvailable: null }),
        reply(404, { onlineAvailable: true }), reply(500, { onlineAvailable: true }), reply(503, null),
        reply(200, null, { jsonThrows: true }),
        async () => { throw new TypeError('Failed to fetch'); },
    ];
    for (const handler of cases) {
        globalThis.fetch = handler;
        assert.equal(await fetchPaymentAvailability(), 'unknown');
    }
});

test('consulta o endpoint existente, sem cache do navegador', async () => {
    let seen;
    globalThis.fetch = async (url, options) => { seen = { url, options }; return reply(200, { onlineAvailable: true })(); };
    await fetchPaymentAvailability();
    assert.match(seen.url, /\/payments\/availability$/);
    assert.equal(seen.options.cache, 'no-store');
    assert.ok(seen.options.signal);
    assert.equal(seen.options.method, undefined, 'somente leitura (GET)');
});

test('resposta que não chega em 5 segundos vira "unknown"', async () => {
    mock.timers.enable({ apis: ['setTimeout'] });
    globalThis.fetch = (url, options) => new Promise((resolve, reject) => {
        options.signal.addEventListener('abort', () => reject(new DOMException('aborted', 'AbortError')));
    });
    const pending = fetchPaymentAvailability();
    mock.timers.tick(5_000);
    assert.equal(await pending, 'unknown');
});
