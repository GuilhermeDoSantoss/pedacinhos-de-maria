/**
 * K2 — Kitchen aberto pelo IP da rede local: API, login e WebSocket vão para o computador de desenvolvimento, e o
 * JWT do funcionário nunca é enviado ao backend de produção. Módulos reais; rede falsa.
 */
import test from 'node:test';
import assert from 'node:assert/strict';

const requests = [];
const sockets = [];
const storage = new Map();
globalThis.window = { location: { hostname: '192.168.0.10' } };
globalThis.localStorage = { getItem: (k) => storage.get(k) ?? null, setItem: (k, v) => storage.set(k, v), removeItem: (k) => storage.delete(k) };
globalThis.fetch = async (url, options = {}) => {
    requests.push({ url: String(url), headers: options.headers ?? {} });
    return { ok: true, status: 200, json: async () => ({ token: 'jwt-ficticio', expiresIn: 3600 }) };
};
globalThis.WebSocket = class { constructor(url) { sockets.push(url); } };

const { CONFIG } = await import('../../kitchen-dashboard/js/config.js');
const { saveSession } = await import('../../kitchen-dashboard/js/auth/session.js');
const { fetchActiveOrders, updateOrderStatus, sendReadyWhatsAppMessage, revokeWhatsAppConsent } =
    await import('../../kitchen-dashboard/js/api/ordersApi.js');
const { login } = await import('../../kitchen-dashboard/js/auth/authApi.js');
const { StompClient } = await import('../../kitchen-dashboard/js/modules/wsClient.js');

test('pela rede local, toda requisição com JWT vai para o computador de desenvolvimento, nunca para produção', async () => {
    saveSession('jwt-ficticio', 3600);
    await login({ email: 'ana@exemplo.test', password: 'senha-ficticia' });
    await fetchActiveOrders();
    await updateOrderStatus('PM-AAAA2345', 'PREPARING');
    await sendReadyWhatsAppMessage('PM-AAAA2345');
    await revokeWhatsAppConsent('PM-AAAA2345');
    new StompClient(CONFIG.WS_URL).connect(() => {}, () => {});

    assert.equal(requests.length, 5);
    for (const request of requests) {
        assert.equal(new URL(request.url).host, '192.168.0.10:8080', request.url);
        assert.ok(!request.url.includes('onrender.com'));
    }
    assert.equal(requests.filter((r) => r.headers.Authorization === 'Bearer jwt-ficticio').length, 4, 'JWT só no servidor local');
    assert.deepEqual(sockets, ['ws://192.168.0.10:8080/ws']);
});
