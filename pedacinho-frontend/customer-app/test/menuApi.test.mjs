/**
 * Leitura do catálogo com tempo limite: um backend que aceita a conexão e não responde (Render acordando) não pode
 * deixar o Customer App carregando para sempre.
 */
import test from 'node:test';
import assert from 'node:assert/strict';

globalThis.window = { location: { hostname: 'localhost' } };
const { fetchMenu, fetchSideDishes, CatalogRequestError } = await import('../js/api/menuApi.js');

const hangingFetch = (_url, { signal }) => new Promise((_resolve, reject) => {
    signal.addEventListener('abort', () => reject(Object.assign(new Error('aborted'), { name: 'AbortError' })));
});
const respond = (status, body = {}) => async () => ({ ok: status >= 200 && status < 300, status, json: async () => body });

test('backend que não responde: a leitura termina com erro transitório no tempo limite', async () => {
    const started = Date.now();
    await assert.rejects(fetchMenu({ timeoutMs: 50, fetchImpl: hangingFetch }), (err) => {
        assert.ok(err instanceof CatalogRequestError);
        assert.equal(err.retryable, true);
        assert.match(err.message, /Tempo esgotado/);
        return true;
    });
    assert.ok(Date.now() - started < 2000, 'não fica pendurada');
});

test('falha de rede é transitória', async () => {
    await assert.rejects(fetchMenu({ fetchImpl: async () => { throw new TypeError('Failed to fetch'); } }),
        (err) => err.retryable === true && /conexão/.test(err.message));
});

for (const status of [502, 503, 504]) {
    test(`HTTP ${status} (backend acordando ou fora) é transitório`, async () => {
        await assert.rejects(fetchMenu({ fetchImpl: respond(status) }), (err) => err.retryable === true && err.status === status);
    });
}

for (const status of [400, 404, 500]) {
    test(`HTTP ${status} não é repetido automaticamente`, async () => {
        await assert.rejects(fetchMenu({ fetchImpl: respond(status) }), (err) => err.retryable === false && err.status === status);
    });
}

test('sucesso devolve o JSON e usa a URL da configuração', async () => {
    let calledWith;
    const menu = await fetchMenu({ fetchImpl: async (url) => { calledWith = url; return respond(200, { meals: [1] })(); } });
    assert.deepEqual(menu, { meals: [1] });
    assert.equal(calledWith, 'http://localhost:8080/api/v1/menu');
    const sides = await fetchSideDishes({ fetchImpl: respond(200, [{ id: 's' }]) });
    assert.deepEqual(sides, [{ id: 's' }]);
});
