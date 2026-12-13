import test from 'node:test';
import assert from 'node:assert/strict';

// config.js lê window.location.hostname ao ser importado
globalThis.window = { location: { hostname: 'localhost' } };
const storage = new Map();
globalThis.localStorage = {
    getItem: (key) => storage.get(key) ?? null,
    setItem: (key, value) => storage.set(key, value),
    removeItem: (key) => storage.delete(key),
};

const { sendReadyWhatsAppMessage, updateOrderStatus, fetchActiveOrders, revokeWhatsAppConsent } = await import('../../kitchen-dashboard/js/api/ordersApi.js');
const { saveSession, clearSession } = await import('../../kitchen-dashboard/js/auth/session.js');

const BASE = 'http://localhost:8080/api/v1';

function mockFetch(responder) {
    const requests = [];
    globalThis.fetch = async (url, options = {}) => {
        requests.push({ url, ...options });
        return responder(url, options);
    };
    return requests;
}

const okResponse = (body = null, status = 200) => ({ ok: true, status, json: async () => body });
const errorResponse = (status, body) => ({
    ok: false,
    status,
    json: body === undefined ? async () => { throw new SyntaxError('Unexpected token <'); } : async () => body,
});

test('sem confirmação, a URL não leva confirmResend (padrão seguro) e usa POST com o JWT', async () => {
    saveSession('jwt-123', 3600);
    const requests = mockFetch(() => okResponse(null, 204));

    await sendReadyWhatsAppMessage('PM-ABC12345');

    assert.equal(requests[0].url, `${BASE}/orders/PM-ABC12345/whatsapp-ready-message`);
    assert.equal(requests[0].method, 'POST');
    assert.equal(requests[0].headers.Authorization, 'Bearer jwt-123');
    clearSession();
});

test('opções vazias ou confirmResend=false nunca enviam a confirmação', async () => {
    const requests = mockFetch(() => okResponse(null, 204));

    await sendReadyWhatsAppMessage('PM-1');
    await sendReadyWhatsAppMessage('PM-1', {});
    await sendReadyWhatsAppMessage('PM-1', { confirmResend: false });

    for (const request of requests) assert.ok(!request.url.includes('confirmResend'), request.url);
});

test('confirmResend=true só quando pedido explicitamente', async () => {
    const requests = mockFetch(() => okResponse(null, 204));

    await sendReadyWhatsAppMessage('PM-1', { confirmResend: true });

    assert.equal(requests[0].url, `${BASE}/orders/PM-1/whatsapp-ready-message?confirmResend=true`);
});

test('o código do pedido é codificado na URL', async () => {
    const requests = mockFetch(() => okResponse(null, 204));

    await sendReadyWhatsAppMessage('PM A/B?x');

    assert.equal(requests[0].url, `${BASE}/orders/PM%20A%2FB%3Fx/whatsapp-ready-message`);
});

test('erro do backend: .status e .apiMessage preservados (inclusive 428, que pede confirmação)', async () => {
    mockFetch(() => errorResponse(428, { status: 428, message: 'pode já ter sido enviado (confirmResend=true)' }));

    await assert.rejects(sendReadyWhatsAppMessage('PM-1'), (error) => {
        assert.equal(error.status, 428);
        assert.equal(error.apiMessage, 'pode já ter sido enviado (confirmResend=true)');
        assert.equal(error.message, 'pode já ter sido enviado (confirmResend=true)');
        return true;
    });
});

test('resposta de erro sem JSON (ex.: página de proxy): mantém o status e não inventa texto do backend', async () => {
    mockFetch(() => errorResponse(502, undefined));

    await assert.rejects(sendReadyWhatsAppMessage('PM-1'), (error) => {
        assert.equal(error.status, 502);
        assert.equal(error.apiMessage, null);
        assert.equal(error.message, 'Erro ao enviar mensagem');
        return true;
    });
});

test('falha de rede: o erro chega sem .status (resultado indeterminado)', async () => {
    globalThis.fetch = async () => { throw new TypeError('Failed to fetch'); };

    await assert.rejects(sendReadyWhatsAppMessage('PM-1'), (error) => {
        assert.equal(error.status, undefined);
        return true;
    });
});

test('updateOrderStatus devolve o pedido persistido (o dashboard usa isso para mover o ticket)', async () => {
    const persisted = { orderCode: 'PM-1', status: 'PREPARING' };
    const requests = mockFetch(() => okResponse(persisted));

    const result = await updateOrderStatus('PM-1', 'PREPARING');

    assert.deepEqual(result, persisted);
    assert.equal(requests[0].method, 'PATCH');
    assert.equal(requests[0].body, JSON.stringify({ newStatus: 'PREPARING' }));
});

test('updateOrderStatus e fetchActiveOrders propagam .status (409/401 tratados pelo dashboard)', async () => {
    mockFetch(() => errorResponse(409, { message: 'transição inválida' }));
    await assert.rejects(updateOrderStatus('PM-1', 'DELIVERED'), (error) => error.status === 409 && error.message === 'transição inválida');

    mockFetch(() => errorResponse(401, undefined));
    await assert.rejects(fetchActiveOrders(), (error) => error.status === 401);
});

// ---------- revokeWhatsAppConsent (C2-E3b) — valores fictícios ----------

test('revokeWhatsAppConsent: POST no endpoint de opt-out existente, com o JWT, sem corpo e sem query', async () => {
    saveSession('jwt-123', 3600);
    const requests = mockFetch(() => okResponse(null, 204));

    const result = await revokeWhatsAppConsent('PM-K7R2M9QX');

    assert.equal(result, undefined);
    assert.equal(requests.length, 1);
    assert.equal(requests[0].url, `${BASE}/orders/PM-K7R2M9QX/whatsapp-opt-out`);
    assert.equal(requests[0].method, 'POST');
    assert.equal(requests[0].headers.Authorization, 'Bearer jwt-123');
    assert.equal(requests[0].body, undefined);
    assert.equal(requests[0].headers['Content-Type'], undefined);
    clearSession();
});

test('revokeWhatsAppConsent: sem sessão, a chamada sai sem Authorization (o backend responde 401)', async () => {
    clearSession();
    const requests = mockFetch(() => errorResponse(401, undefined));

    await assert.rejects(revokeWhatsAppConsent('PM-K7R2M9QX'), (error) => error.status === 401);
    assert.equal(requests[0].headers.Authorization, undefined);
});

test('revokeWhatsAppConsent: normaliza o código (espaços e maiúsculas no formato atual) e mantém legado intacto', async () => {
    const requests = mockFetch(() => okResponse(null, 204));

    await revokeWhatsAppConsent('  pm-k7r2m9qx ');
    await revokeWhatsAppConsent(' pedido_legado-1 ');

    assert.equal(requests[0].url, `${BASE}/orders/PM-K7R2M9QX/whatsapp-opt-out`);
    assert.equal(requests[1].url, `${BASE}/orders/pedido_legado-1/whatsapp-opt-out`);
});

test('revokeWhatsAppConsent: código vazio ou fora do contrato é recusado sem nenhuma requisição', async () => {
    const requests = mockFetch(() => okResponse(null, 204));

    for (const value of ['', '   ', null, undefined, 'PM A/B', '../admin', 'PM-1?x=1', 'PM-1#a', 'A'.repeat(33)]) {
        await assert.rejects(revokeWhatsAppConsent(value), (error) => {
            assert.equal(error.invalidOrderCode, true);
            assert.equal(error.status, undefined);
            return true;
        }, String(value));
    }
    assert.equal(requests.length, 0);
});

test('revokeWhatsAppConsent: erro do backend preserva .status e .apiMessage (404, 422, 403, 500)', async () => {
    for (const [status, message] of [[404, 'Pedido não encontrado'], [422, 'Pedido sem telefone válido'],
        [403, 'Forbidden'], [500, 'Ocorreu um erro inesperado. Tente novamente em instantes.']]) {
        mockFetch(() => errorResponse(status, { status, message }));
        await assert.rejects(revokeWhatsAppConsent('PM-K7R2M9QX'), (error) => {
            assert.equal(error.status, status);
            assert.equal(error.apiMessage, message);
            assert.equal(error.message, message);
            return true;
        });
    }
});

test('revokeWhatsAppConsent: erro sem JSON ou com JSON inesperado mantém o status e não inventa mensagem do backend', async () => {
    mockFetch(() => errorResponse(502, undefined));
    await assert.rejects(revokeWhatsAppConsent('PM-K7R2M9QX'), (error) => {
        assert.equal(error.status, 502);
        assert.equal(error.apiMessage, null);
        assert.equal(error.message, 'Erro ao registrar a recusa de WhatsApp');
        return true;
    });

    mockFetch(() => errorResponse(500, ['inesperado']));
    await assert.rejects(revokeWhatsAppConsent('PM-K7R2M9QX'), (error) => error.status === 500 && error.apiMessage === null);

    mockFetch(() => errorResponse(500, { message: 42 }));
    await assert.rejects(revokeWhatsAppConsent('PM-K7R2M9QX'), (error) => error.status === 500 && error.apiMessage === null);
});

test('revokeWhatsAppConsent: qualquer 2xx conta como registrado e o corpo não é lido', async () => {
    let bodyRead = false;
    mockFetch(() => ({ ok: true, status: 200, json: async () => { bodyRead = true; return {}; } }));

    await revokeWhatsAppConsent('PM-K7R2M9QX');
    assert.equal(bodyRead, false);
});

test('revokeWhatsAppConsent: falha de rede chega sem .status (resultado indeterminado)', async () => {
    globalThis.fetch = async () => { throw new TypeError('Failed to fetch'); };
    await assert.rejects(revokeWhatsAppConsent('PM-K7R2M9QX'), (error) => error.status === undefined);
});

test('revokeWhatsAppConsent: não escreve no console (JWT e código nunca vão para log)', async () => {
    saveSession('jwt-secreto-ficticio', 3600);
    const original = { log: console.log, info: console.info, warn: console.warn, error: console.error, debug: console.debug };
    const written = [];
    for (const level of Object.keys(original)) console[level] = (...args) => written.push(args);
    try {
        mockFetch(() => okResponse(null, 204));
        await revokeWhatsAppConsent('PM-K7R2M9QX');
        mockFetch(() => errorResponse(500, undefined));
        await revokeWhatsAppConsent('PM-K7R2M9QX').catch(() => {});
        await revokeWhatsAppConsent('').catch(() => {});
    } finally {
        Object.assign(console, original);
        clearSession();
    }
    assert.deepEqual(written, []);
});

test('updateOrderStatus também codifica o código do pedido na URL', async () => {
    const requests = mockFetch(() => okResponse({ orderCode: 'PM 1/x', status: 'PREPARING' }));

    await updateOrderStatus('PM 1/x?y', 'PREPARING');

    assert.equal(requests[0].url, `${BASE}/kitchen/orders/PM%201%2Fx%3Fy/status`);
});
