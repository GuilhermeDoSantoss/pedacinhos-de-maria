/**
 * K2 — Kitchen aberto num endereço desconhecido: o painel não carrega e nada é enviado a lugar nenhum — nem
 * requisição, nem WebSocket, nem o JWT que estiver guardado. Módulos reais; rede falsa.
 */
import test from 'node:test';
import assert from 'node:assert/strict';

const calls = [];
const notices = [];
globalThis.window = { location: { hostname: 'preview-123.onrender.com' } };
globalThis.localStorage = { getItem: () => JSON.stringify({ token: 'jwt-ficticio', expiresAt: Date.now() + 3_600_000 }), setItem() {}, removeItem() {} };
globalThis.fetch = async (url) => { calls.push(`fetch ${url}`); throw new Error('não deveria ser chamado'); };
globalThis.WebSocket = class { constructor(url) { calls.push(`ws ${url}`); } };
globalThis.document = {
    body: { prepend: (node) => notices.push(node) },
    createElement: () => ({ style: {}, textContent: '', setAttribute() {} }),
    addEventListener: () => calls.push('listener'),
    querySelector: () => null,
};

test('endereço desconhecido: nenhum módulo que fala com o backend carrega, e a tela explica o motivo', async () => {
    for (const module of ['dashboard.js', 'api/ordersApi.js', 'auth/authApi.js']) {
        await assert.rejects(import(`../../kitchen-dashboard/js/${module}`), /Ambiente não reconhecido/, module);
    }
    assert.deepEqual(calls, [], 'nenhuma requisição, WebSocket ou inicialização do painel');
    assert.ok(notices.length >= 1);
    assert.match(notices[0].textContent, /não está configurado/);
});
