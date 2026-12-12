/**
 * A1 — escolha do backend pelo Admin: só o que é conhecido. Produção apenas no hostname publicado; ambiente
 * local reconhecido usa o backend de desenvolvimento; endereço desconhecido não recebe destino nenhum.
 */
import test from 'node:test';
import assert from 'node:assert/strict';

globalThis.window = { location: { hostname: 'localhost' } };
const { resolveBackend, CONFIG } = await import('../../admin/js/config.js');

test('localhost e equivalentes usam o backend local', () => {
    for (const host of ['localhost', '127.0.0.1', '0.0.0.0', '[::1]', 'LOCALHOST']) {
        assert.deepEqual(resolveBackend(host), { environment: 'development', API_BASE_URL: 'http://localhost:8080/api/v1' }, host);
    }
    assert.equal(CONFIG.API_BASE_URL, 'http://localhost:8080/api/v1');
});

test('rede local (IP privado, nome de máquina, .local) usa a porta 8080 do mesmo computador, nunca produção', () => {
    for (const host of ['192.168.0.15', '10.0.0.7', '172.16.4.2', '172.31.255.1', 'notebook', 'notebook.local', 'admin.localhost']) {
        const backend = resolveBackend(host);
        assert.equal(backend.environment, 'development', host);
        assert.equal(backend.API_BASE_URL, `http://${host}:8080/api/v1`, host);
    }
});

test('o hostname publicado do Admin usa o backend de produção por HTTPS', () => {
    assert.deepEqual(resolveBackend('pedacinho-admin.onrender.com'),
        { environment: 'production', API_BASE_URL: 'https://pedacinho-de-maria.onrender.com/api/v1' });
});

test('endereço desconhecido não recebe backend nenhum (nem produção, nem localhost)', () => {
    for (const host of ['preview-123.onrender.com', 'pedacinho-admin.onrender.com.evil.test', 'evil-pedacinho-admin.onrender.com',
        'pedacinho-dashboard.onrender.com', 'exemplo.com', '8.8.8.8', '172.32.0.1', '192.169.1.1', 'a.b.local', '', null, undefined]) {
        assert.deepEqual(resolveBackend(host), { environment: 'unknown', API_BASE_URL: null }, String(host));
    }
});
