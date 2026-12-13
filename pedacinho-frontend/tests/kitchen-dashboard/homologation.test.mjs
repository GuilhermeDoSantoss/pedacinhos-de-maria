/**
 * Homologação: o Static Site de homologação usa SOMENTE o backend de homologação, e nenhum outro endereço chega nele.
 * Produção continua restrita ao próprio hostname publicado. Nenhum teste acessa a rede.
 */
import test from 'node:test';
import assert from 'node:assert/strict';

globalThis.window = { location: { hostname: 'localhost' } };
const { resolveBackend } = await import('../../kitchen-dashboard/js/config.js');

const HML_HOST = 'pedacinho-dashboard-hml.onrender.com';
const HML_BACKEND = 'pedacinho-backend-hml.onrender.com';

test('kitchen-dashboard: hostname de homologação usa só o backend de homologação', () => {
    const resolved = resolveBackend(HML_HOST);
    assert.equal(resolved.environment, 'homologation');
    assert.equal(resolved.API_BASE_URL, `https://${HML_BACKEND}/api/v1`);
    assert.equal(resolved.WS_URL, `wss://${HML_BACKEND}/ws`);
});

test('kitchen-dashboard: parecidos com o hostname de homologação não recebem backend', () => {
    for (const host of [`evil-${HML_HOST}`, `${HML_HOST}.evil.example`, HML_BACKEND, 'preview-hml.onrender.com']) {
        assert.equal(resolveBackend(host).API_BASE_URL, null, host);
    }
});

test('kitchen-dashboard: produção nunca aponta para homologação e homologação nunca aponta para produção', () => {
    assert.ok(!resolveBackend(HML_HOST).API_BASE_URL.includes('pedacinho-de-maria.onrender.com'));
    for (const host of ['localhost', '192.168.0.10']) {
        assert.ok(!String(resolveBackend(host).API_BASE_URL).includes('-hml.'), host);
    }
});
