/**
 * K2 — Customer App aberto pelo IP da rede local (ex.: celular no Wi-Fi): cardápio, pedido e PIX vão para o
 * computador de desenvolvimento, nunca para o backend de produção. Módulos reais; rede falsa; dados fictícios.
 */
import test from 'node:test';
import assert from 'node:assert/strict';

const requests = [];
globalThis.window = { location: { hostname: '10.0.0.5' } };
globalThis.fetch = async (url, options = {}) => {
    requests.push({ url: String(url), method: options.method ?? 'GET' });
    return { ok: true, status: 200, json: async () => ({}) };
};

const { CONFIG } = await import('../js/config.js');
const orderApi = await import('../js/api/orderApi.js');
const menuApi = await import('../js/api/menuApi.js');

test('pela rede local, nenhuma chamada do Customer App alcança produção', async () => {
    assert.equal(CONFIG.API_BASE_URL, 'http://10.0.0.5:8080/api/v1');
    assert.equal(CONFIG.WS_URL, 'ws://10.0.0.5:8080/ws');

    const called = [];
    for (const [name, fn] of [...Object.entries(orderApi), ...Object.entries(menuApi)]) {
        if (typeof fn !== 'function' || /Error$/.test(name)) continue;
        called.push(name);
        try { await fn('PM-AAAA2345', {}); } catch { /* só interessa PARA ONDE a chamada foi */ }
    }

    assert.ok(called.includes('createOrder') && called.includes('createPayment'), `funções exercitadas: ${called}`);
    assert.ok(requests.length >= 4, `requisições: ${requests.length}`);
    for (const request of requests) {
        assert.equal(new URL(request.url).host, '10.0.0.5:8080', request.url);
        assert.ok(!request.url.includes('onrender.com'));
    }
});
