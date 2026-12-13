/**
 * K2 — identificação de ambiente do Kitchen Dashboard: só o hostname publicado usa o backend de produção; localhost, rede
 * local e nomes locais usam o backend de desenvolvimento; qualquer outro endereço não recebe backend nenhum.
 * Nenhum teste acessa a rede.
 */
import test from 'node:test';
import assert from 'node:assert/strict';

const PROD_HOST = 'pedacinho-dashboard.onrender.com';
globalThis.window = { location: { hostname: 'localhost' } };
const { resolveBackend, CONFIG } = await import('../../kitchen-dashboard/js/config.js');

const PROD_API = 'https://pedacinho-de-maria.onrender.com/api/v1';
const PROD_WS = 'wss://pedacinho-de-maria.onrender.com/ws';
const LOCAL = { environment: 'development', API_BASE_URL: 'http://localhost:8080/api/v1', WS_URL: 'ws://localhost:8080/ws' };
const lan = (host) => ({ environment: 'development', API_BASE_URL: `http://${host}:8080/api/v1`, WS_URL: `ws://${host}:8080/ws` });
const UNKNOWN = { environment: 'unknown', API_BASE_URL: null, WS_URL: null };

const CASES = [
    ['localhost', LOCAL],
    ['127.0.0.1', LOCAL],
    ['0.0.0.0', LOCAL],
    ['[::1]', LOCAL],
    ['192.168.0.10', lan('192.168.0.10')],
    ['192.168.1.254', lan('192.168.1.254')],
    ['10.0.0.5', lan('10.0.0.5')],
    ['10.255.255.255', lan('10.255.255.255')],
    ['172.16.0.1', lan('172.16.0.1')],
    ['172.31.255.254', lan('172.31.255.254')],
    ['notebook.local', lan('notebook.local')],
    ['pedacinho.localhost', lan('pedacinho.localhost')],
    ['notebook-cozinha', lan('notebook-cozinha')],
    [PROD_HOST, { environment: 'production', API_BASE_URL: PROD_API, WS_URL: PROD_WS }],
    // fora das faixas privadas, parecidos com produção ou simplesmente desconhecidos: nunca produção, nunca um palpite
    ['172.15.0.1', UNKNOWN],
    ['172.32.0.1', UNKNOWN],
    ['192.169.0.1', UNKNOWN],
    ['11.0.0.1', UNKNOWN],
    ['8.8.8.8', UNKNOWN],
    ['10.0.0.5.evil.example', UNKNOWN],
    ['192.168.0.10.evil.example', UNKNOWN],
    [`${PROD_HOST}.evil.example`, UNKNOWN],
    [`evil-${PROD_HOST}`, UNKNOWN],
    [PROD_HOST.toUpperCase() + 'x', UNKNOWN],
    ['pedacinho-de-maria.onrender.com', UNKNOWN],
    ['preview-123.onrender.com', UNKNOWN],
    ['exemplo.ngrok.io', UNKNOWN],
    ['', UNKNOWN],
];

for (const [hostname, expected] of CASES) {
    test(`resolveBackend("${hostname}") → ${expected.environment}`, () => {
        assert.deepEqual(resolveBackend(hostname), expected);
    });
}

test('maiúsculas no hostname de produção não mudam o resultado (o navegador já normaliza)', () => {
    assert.equal(resolveBackend(PROD_HOST.toUpperCase()).environment, 'production');
});

test('HTTP e WebSocket sempre apontam para o MESMO servidor', () => {
    for (const [hostname] of CASES) {
        const { API_BASE_URL, WS_URL } = resolveBackend(hostname);
        if (API_BASE_URL === null) { assert.equal(WS_URL, null); continue; }
        assert.equal(new URL(API_BASE_URL).host, new URL(WS_URL).host, hostname);
        assert.equal(new URL(API_BASE_URL).protocol === 'https:', new URL(WS_URL).protocol === 'wss:', hostname);
    }
});

test('só o hostname publicado deste frontend alcança o backend de produção', () => {
    const reachProduction = CASES.filter(([hostname]) => (resolveBackend(hostname).API_BASE_URL ?? '').includes('onrender.com'));
    assert.deepEqual(reachProduction.map(([hostname]) => hostname), [PROD_HOST]);
});

test('CONFIG em localhost continua igual ao contrato atual', () => {
    assert.equal(CONFIG.API_BASE_URL, 'http://localhost:8080/api/v1');
    assert.equal(CONFIG.WS_URL, 'ws://localhost:8080/ws');
});

test('CONFIG no hostname publicado usa produção; na rede local usa o próprio computador de desenvolvimento', async () => {
    globalThis.window.location.hostname = PROD_HOST;
    const prod = (await import('../../kitchen-dashboard/js/config.js?k2=prod')).CONFIG;
    assert.equal(prod.API_BASE_URL, PROD_API);
    assert.equal(prod.WS_URL, PROD_WS);

    globalThis.window.location.hostname = '192.168.0.10';
    const lanConfig = (await import('../../kitchen-dashboard/js/config.js?k2=lan')).CONFIG;
    assert.equal(lanConfig.API_BASE_URL, 'http://192.168.0.10:8080/api/v1');
    assert.equal(lanConfig.WS_URL, 'ws://192.168.0.10:8080/ws');
});

test('endereço desconhecido: o módulo não carrega, avisa na tela e não escolhe backend nenhum', async () => {
    const body = { children: [], prepend(node) { this.children.unshift(node); } };
    globalThis.document = {
        body,
        createElement: () => ({ attributes: {}, style: {}, textContent: '', setAttribute(k, v) { this.attributes[k] = v; } }),
    };
    globalThis.window.location.hostname = 'preview-123.onrender.com';

    await assert.rejects(import('../../kitchen-dashboard/js/config.js?k2=unknown'), /Ambiente não reconhecido/);

    assert.equal(body.children.length, 1);
    assert.equal(body.children[0].attributes.role, 'alert');
    assert.match(body.children[0].textContent, /não está configurado/);
    assert.match(body.children[0].textContent, /preview-123\.onrender\.com/);
    delete globalThis.document;
});
