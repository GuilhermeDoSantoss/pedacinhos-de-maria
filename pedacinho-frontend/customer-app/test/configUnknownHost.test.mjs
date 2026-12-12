/**
 * K2 — Customer App aberto num endereço desconhecido: nada carrega e nada é enviado — nem pedido, nem cobrança,
 * nem dado pessoal. Módulos reais; rede falsa.
 */
import test from 'node:test';
import assert from 'node:assert/strict';

const calls = [];
const notices = [];
globalThis.window = { location: { hostname: 'exemplo.ngrok.io' } };
globalThis.fetch = async (url) => { calls.push(`fetch ${url}`); throw new Error('não deveria ser chamado'); };
globalThis.WebSocket = class { constructor(url) { calls.push(`ws ${url}`); } };
globalThis.document = {
    body: { prepend: (node) => notices.push(node) },
    createElement: () => ({ style: {}, textContent: '', setAttribute() {} }),
    addEventListener: () => calls.push('listener'),
    querySelector: () => null,
};

test('endereço desconhecido: os módulos de pedido, pagamento e cardápio não carregam', async () => {
    for (const module of ['api/orderApi.js', 'api/menuApi.js', 'main.js']) {
        await assert.rejects(import(`../js/${module}`), /Ambiente não reconhecido/, module);
    }
    assert.deepEqual(calls, []);
    assert.ok(notices.length >= 1);
    assert.match(notices[0].textContent, /não está configurado/);
});
