/**
 * K3 — a cozinha diante de requisições HTTP sem resposta: dashboard.js, ordersApi.js, wsClient.js, ColumnManager e
 * renderer REAIS. Só o navegador é falso (DOM mínimo, WebSocket, fetch, localStorage e timers). Cada cenário começa
 * um turno novo. Valores fictícios.
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import { installFakeDom, findTicket, columnOf, allTickets, makeOrder, FakeElement } from './fakeDom.mjs';

const storage = new Map();
const env = { alerts: [], confirms: [], confirmAnswers: [], reloads: 0, sockets: [], timeouts: [], requests: [], routes: {} };
let dom;
let server;
let scenario = 0;
let timerId = 0;

class FakeWebSocket {
    static OPEN = 1;
    constructor(url) { this.url = url; this.readyState = 1; this.sent = []; env.sockets.push(this); }
    send(frame) { this.sent.push(frame); }
    close() { this.readyState = 3; }
    open() { this.onopen?.(); }
    receive(frame) { this.onmessage?.({ data: frame }); }
    drop() { this.readyState = 3; this.onclose?.(); }
}

globalThis.WebSocket = FakeWebSocket;
globalThis.window = {
    location: { hostname: 'localhost', reload: () => { env.reloads += 1; } },
    confirm: (message) => { env.confirms.push(message); return env.confirmAnswers.shift() ?? false; },
};
globalThis.alert = (message) => env.alerts.push(message);
globalThis.localStorage = { getItem: (k) => storage.get(k) ?? null, setItem: (k, v) => storage.set(k, v), removeItem: (k) => storage.delete(k) };
globalThis.setTimeout = (fn, ms) => { const id = ++timerId; env.timeouts.push({ id, fn, ms }); return id; };
globalThis.clearTimeout = (id) => { const i = env.timeouts.findIndex((t) => t.id === id); if (i >= 0) env.timeouts.splice(i, 1); };
const realConsoleError = console.error;
console.error = () => {};

const json = (status, body) => ({ ok: status >= 200 && status < 300, status, json: async () => body });
/** Nunca responde; rejeita com AbortError quando cancelada, como o fetch real. */
const hang = (request) => new Promise((resolve, reject) => {
    request.signal?.addEventListener('abort', () => reject(new DOMException('The operation was aborted.', 'AbortError')));
});
globalThis.fetch = async (url, options = {}) => {
    const request = { url, method: options.method ?? 'GET', headers: options.headers ?? {}, signal: options.signal };
    env.requests.push(request);
    for (const [pattern, handler] of Object.entries(env.routes)) {
        if ((request.method + ' ' + url).match(new RegExp(pattern))) return handler(request);
    }
    throw new Error(`rota não prevista no teste: ${request.method} ${url}`);
};

const { saveSession } = await import('../../kitchen-dashboard/js/auth/session.js');
const { REQUEST_TIMEOUTS_MS } = await import('../../kitchen-dashboard/js/api/ordersApi.js');

const CONNECTED = 'CONNECTED\nversion:1.2\n\n\0';
const flush = () => new Promise((resolve) => setImmediate(resolve));
const settle = async () => { for (let i = 0; i < 6; i += 1) await flush(); };
const socket = () => env.sockets.at(-1);
const count = (method, pattern) => env.requests.filter((r) => r.method === method && pattern.test(r.url)).length;
const gets = () => count('GET', /kitchen\/orders$/);
const patches = () => count('PATCH', /\/status$/);
const banner = () => dom.fixed['#board-error'];
const bannerVisible = () => !banner().classList.contains('hidden');
const codes = () => allTickets(dom.columns).map((ticket) => ticket.dataset.orderCode).sort();
const advance = (code) => findTicket(dom.columns, code).querySelector('.ticket__action').click();
const GET_ORDERS = 'GET .*/kitchen/orders$';
const LOST = /Conexão com a cozinha interrompida/;

/** Dispara o limite de tempo da requisição HTTP pendente (não confundir com o timer de reconexão do WebSocket). */
async function expireRequest(key) {
    const index = env.timeouts.findIndex((t) => t.ms === REQUEST_TIMEOUTS_MS[key]);
    assert.notEqual(index, -1, `há uma requisição pendente com limite de ${REQUEST_TIMEOUTS_MS[key]} ms`);
    env.timeouts.splice(index, 1)[0].fn();
    await settle();
}
const requestTimers = () => env.timeouts.filter((t) => Object.values(REQUEST_TIMEOUTS_MS).includes(t.ms)).length;
async function reconnect() {
    const index = env.timeouts.findIndex((t) => t.ms <= 1000);
    env.timeouts.splice(index, 1)[0].fn();
    socket().open();
    socket().receive(CONNECTED);
    await settle();
}

async function loadPage() {
    dom = installFakeDom();
    Object.assign(dom.fixed, {
        '#optout-form': new FakeElement('form'), '#optout-code': new FakeElement('input'),
        '#optout-submit': new FakeElement('button'), '#optout-form-status': new FakeElement('p'),
    });
    env.alerts.length = 0; env.confirms.length = 0; env.confirmAnswers.length = 0; env.sockets.length = 0;
    env.timeouts.length = 0; env.requests.length = 0; env.reloads = 0; env.routes = {};
    storage.clear();
    saveSession('jwt-test', 3600);
    server = [makeOrder({ orderCode: 'PM-1', status: 'RECEIVED' }), makeOrder({ orderCode: 'PM-2', status: 'READY', timerState: null })];
    env.routes[GET_ORDERS] = () => json(200, server);
    scenario += 1;
    await import(`../../kitchen-dashboard/js/dashboard.js?k3=${scenario}`);
    dom.documentHandlers.DOMContentLoaded();
}

async function startConnected() {
    await loadPage();
    dom.fixed['#start-shift-button'].click();
    await settle();
    socket().open();
    socket().receive(CONNECTED);
    await settle();
}

test('1 e 20. fluxo normal: uma consulta na carga, leitura e confirmação ao conectar, um PATCH por clique, nenhum timer de requisição sobrando', async () => {
    await startConnected();
    assert.equal(gets(), 3, 'carga do turno, leitura ao conectar e uma leitura de confirmação');
    assert.deepEqual(codes(), ['PM-1', 'PM-2']);
    assert.equal(bannerVisible(), false);

    env.routes['PATCH .*/kitchen/orders/PM-1/status'] = () => json(200, makeOrder({ orderCode: 'PM-1', status: 'PREPARING' }));
    advance('PM-1');
    await settle();

    assert.equal(patches(), 1);
    assert.equal(gets(), 3, 'avançar com sucesso não dispara consulta extra');
    assert.equal(columnOf(dom.columns, 'PM-1'), 'PREPARING');
    assert.equal(requestTimers(), 0);
    assert.deepEqual(env.alerts, []);
});

test('2 e 6. carga inicial que nunca responde: expira, avisa na tela, não vira "sessão expirada" e não entra em loop', async () => {
    await loadPage();
    env.routes[GET_ORDERS] = hang;
    dom.fixed['#start-shift-button'].click();
    await settle();
    assert.equal(bannerVisible(), false, 'ainda aguardando');
    assert.equal(env.sockets.length, 0, 'o tempo real só começa depois da carga');

    await expireRequest('fetchOrders');

    assert.equal(bannerVisible(), true);
    assert.match(banner().textContent, /demorou para responder/);
    assert.match(banner().textContent, /Não foi possível carregar os pedidos/);
    assert.equal(env.requests[0].signal.aborted, true);
    assert.equal(gets(), 1, 'nenhuma nova tentativa automática');
    assert.deepEqual(env.alerts, []);
    assert.equal(env.reloads, 0);
    assert.notEqual(storage.get('pedacinho_kitchen_session'), undefined, 'a sessão continua válida');
    assert.equal(env.sockets.length, 1, 'o painel segue para o tempo real, que recupera os pedidos ao conectar');

    env.routes[GET_ORDERS] = () => json(200, server);
    socket().open();
    socket().receive(CONNECTED);
    await settle();
    assert.equal(bannerVisible(), false);
    assert.deepEqual(codes(), ['PM-1', 'PM-2']);
});

test('3 e 18. consulta que expira e responde depois: a resposta atrasada não mexe no quadro nem apaga o aviso', async () => {
    await startConnected();
    let release;
    env.routes[GET_ORDERS] = () => new Promise((resolve) => { release = () => resolve(json(200, [makeOrder({ orderCode: 'PM-VELHO', status: 'RECEIVED' })])); });
    socket().drop();
    await reconnect();
    await expireRequest('fetchOrders');
    assert.match(banner().textContent, /Não foi possível atualizar os pedidos/);

    release();
    await settle();
    assert.deepEqual(codes(), ['PM-1', 'PM-2']);
    assert.match(banner().textContent, /Não foi possível atualizar os pedidos/);
});

test('4 e 5. erro de rede e erro 500 na consulta: aviso de pedidos não atualizados, lista preservada', async () => {
    for (const failure of [() => { throw new TypeError('Failed to fetch'); }, () => json(500, { message: 'erro interno detalhado' })]) {
        await startConnected();
        env.routes[GET_ORDERS] = failure;
        socket().drop();
        await reconnect();

        assert.equal(bannerVisible(), true);
        assert.match(banner().textContent, /Não foi possível atualizar os pedidos/);
        assert.doesNotMatch(banner().textContent, /erro interno detalhado|Failed to fetch/);
        assert.deepEqual(codes(), ['PM-1', 'PM-2']);
        assert.equal(requestTimers(), 0);
    }
});

test('19. WebSocket reconectou mas a consulta de recuperação expirou: o aviso continua indicando sincronização incompleta', async () => {
    await startConnected();
    socket().drop();
    assert.match(banner().textContent, LOST);
    env.routes[GET_ORDERS] = hang;
    const before = gets();

    await reconnect();
    assert.match(banner().textContent, LOST, 'reconectado, aguardando a consulta: o aviso de conexão continua');
    await expireRequest('fetchOrders');

    assert.equal(bannerVisible(), true);
    assert.match(banner().textContent, /demorou para responder/);
    assert.match(banner().textContent, /Não foi possível atualizar os pedidos/);
    assert.deepEqual(codes(), ['PM-1', 'PM-2'], 'pedidos exibidos preservados');
    assert.equal(gets(), before + 1, 'sem polling: uma única consulta');
    assert.equal(env.timeouts.length, 0, 'nenhuma tentativa agendada');

    env.routes[GET_ORDERS] = () => json(200, server);
    socket().drop();
    await reconnect();
    assert.equal(bannerVisible(), false, 'a reconexão seguinte, com a consulta funcionando, limpa o aviso');
});

test('9, 10 e 11. PATCH sem resposta mas APLICADO no servidor: não repete, não afirma falha, reconsulta e mostra o estado real', async () => {
    await startConnected();
    env.routes['PATCH .*/kitchen/orders/PM-1/status'] = (request) => {
        server = [makeOrder({ orderCode: 'PM-1', status: 'PREPARING' }), makeOrder({ orderCode: 'PM-2', status: 'READY', timerState: null })];
        return hang(request); // o servidor aplicou, mas a resposta se perdeu
    };
    const getsBefore = gets();

    advance('PM-1');
    advance('PM-1'); // clique repetido enquanto aguarda
    await settle();
    assert.equal(patches(), 1);
    assert.equal(columnOf(dom.columns, 'PM-1'), 'RECEIVED', 'nada muda na tela antes de uma resposta');

    await expireRequest('updateStatus');

    assert.equal(patches(), 1, 'nenhum PATCH automático depois do tempo esgotado');
    assert.equal(env.alerts.length, 1);
    assert.match(env.alerts[0], /Não foi possível confirmar/);
    assert.doesNotMatch(env.alerts[0], /Tente novamente|falhou/i);
    assert.equal(gets(), getsBefore + 1, 'uma reconsulta segura do estado atual');
    assert.equal(columnOf(dom.columns, 'PM-1'), 'PREPARING', 'a tela mostra o que o backend persistiu');
    assert.deepEqual(codes(), ['PM-1', 'PM-2'], 'sem duplicatas');
    assert.equal(requestTimers(), 0);

    // o próximo clique é uma nova ação do funcionário e pede o PRÓXIMO estado: o pedido não avança duas vezes sozinho
    env.routes['PATCH .*/kitchen/orders/PM-1/status'] = () => json(200, makeOrder({ orderCode: 'PM-1', status: 'READY', timerState: null }));
    advance('PM-1');
    await settle();
    assert.equal(patches(), 2);
    assert.equal(columnOf(dom.columns, 'PM-1'), 'READY');
});

test('9b. PATCH sem resposta e NÃO aplicado: a reconsulta mantém o pedido onde estava e o botão volta a funcionar', async () => {
    await startConnected();
    env.routes['PATCH .*/kitchen/orders/PM-1/status'] = hang;

    advance('PM-1');
    await settle();
    await expireRequest('updateStatus');

    assert.match(env.alerts[0], /Não foi possível confirmar/);
    assert.equal(columnOf(dom.columns, 'PM-1'), 'RECEIVED');
    assert.equal(patches(), 1);

    env.routes['PATCH .*/kitchen/orders/PM-1/status'] = () => json(200, makeOrder({ orderCode: 'PM-1', status: 'PREPARING' }));
    advance('PM-1');
    await settle();
    assert.equal(patches(), 2, 'novo PATCH só por novo clique');
    assert.equal(columnOf(dom.columns, 'PM-1'), 'PREPARING');
});

test('9c. falha de rede no PATCH tem o mesmo tratamento do tempo esgotado; se a reconsulta também falhar, a tela avisa', async () => {
    await startConnected();
    env.routes['PATCH .*/kitchen/orders/PM-1/status'] = () => { throw new TypeError('Failed to fetch'); };
    env.routes[GET_ORDERS] = hang;

    advance('PM-1');
    await settle();
    assert.match(env.alerts[0], /Não foi possível confirmar/);
    assert.equal(patches(), 1);

    await expireRequest('fetchOrders');
    assert.equal(bannerVisible(), true);
    assert.match(banner().textContent, /Não foi possível confirmar a situação dos pedidos/);
    assert.equal(columnOf(dom.columns, 'PM-1'), 'RECEIVED');
});

test('12. 401 continua sendo sessão expirada; tempo esgotado nunca é tratado como 401', async () => {
    await startConnected();
    env.routes['PATCH .*/kitchen/orders/PM-1/status'] = hang;
    advance('PM-1');
    await settle();
    await expireRequest('updateStatus');
    assert.equal(env.reloads, 0);
    assert.notEqual(storage.get('pedacinho_kitchen_session'), undefined);
    assert.ok(!env.alerts.some((text) => /sessão expirou/.test(text)));

    env.alerts.length = 0;
    env.routes['PATCH .*/kitchen/orders/PM-1/status'] = () => json(401, { message: 'Credenciais inválidas' });
    advance('PM-1');
    await settle();
    assert.match(env.alerts[0], /sessão expirou/);
    assert.equal(env.reloads, 1);
    assert.equal(storage.get('pedacinho_kitchen_session'), undefined);
});

test('13. 403 continua avisando falta de permissão, sem reconsulta e sem sair da sessão', async () => {
    await startConnected();
    env.routes['PATCH .*/kitchen/orders/PM-1/status'] = () => json(403, { message: 'Acesso negado' });
    const before = gets();

    advance('PM-1');
    await settle();

    assert.deepEqual(env.alerts, ['Você não tem permissão para essa ação.']);
    assert.equal(gets(), before);
    assert.equal(env.reloads, 0);
});

test('14. 404 e 409 continuam avisando que o pedido mudou em outro lugar e ressincronizando', async () => {
    for (const status of [404, 409]) {
        await startConnected();
        env.routes['PATCH .*/kitchen/orders/PM-1/status'] = () => json(status, { message: 'conflito' });
        const before = gets();

        advance('PM-1');
        await settle();

        assert.match(env.alerts[0], /alterado em outro lugar/);
        assert.equal(gets(), before + 1);
        assert.equal(patches(), 1);
    }
});

const UNCONFIRMED = /Não foi possível confirmar se o pedido foi atualizado/;
const kitchenMessage = (payload) => `MESSAGE\ndestination:/topic/kitchen-orders\nsubscription:sub-0\n\n${JSON.stringify(payload)}\0`;

test('14b. PATCH responde 500 DEPOIS de persistir: não repete, não manda tentar de novo, reconsulta e mostra o estado real', async () => {
    await startConnected();
    env.routes['PATCH .*/kitchen/orders/PM-1/status'] = () => {
        server = [makeOrder({ orderCode: 'PM-1', status: 'PREPARING' }), makeOrder({ orderCode: 'PM-2', status: 'READY', timerState: null })];
        return json(500, { message: 'erro interno detalhado' });
    };
    const before = gets();

    advance('PM-1');
    await settle();

    assert.equal(env.alerts.length, 1);
    assert.match(env.alerts[0], UNCONFIRMED);
    assert.match(env.alerts[0], /confira o pedido antes de avançar de novo/);
    assert.doesNotMatch(env.alerts[0], /Tente novamente|erro interno detalhado/);
    assert.equal(patches(), 1, 'nenhum PATCH automático adicional');
    assert.equal(gets(), before + 1, 'uma única reconsulta');
    assert.equal(columnOf(dom.columns, 'PM-1'), 'PREPARING', 'a tela mostra o que o backend persistiu');
    assert.deepEqual(codes(), ['PM-1', 'PM-2']);
    assert.equal(bannerVisible(), false);
    assert.equal(env.timeouts.length, 0, 'sem polling nem nova tentativa agendada');
});

test('14c. PATCH responde 500 SEM persistir: o pedido fica onde estava e só um novo clique envia outro PATCH', async () => {
    await startConnected();
    env.routes['PATCH .*/kitchen/orders/PM-1/status'] = () => json(500, { message: 'erro' });
    const before = gets();

    advance('PM-1');
    await settle();

    assert.match(env.alerts[0], UNCONFIRMED);
    assert.equal(gets(), before + 1);
    assert.equal(patches(), 1);
    assert.equal(columnOf(dom.columns, 'PM-1'), 'RECEIVED');

    env.routes['PATCH .*/kitchen/orders/PM-1/status'] = () => json(200, makeOrder({ orderCode: 'PM-1', status: 'PREPARING' }));
    advance('PM-1');
    await settle();
    assert.equal(patches(), 2);
    assert.equal(columnOf(dom.columns, 'PM-1'), 'PREPARING');
});

test('14d. 502, 503 e 504 no PATCH (proxy ou servidor indisponível) também são resultado não confirmado', async () => {
    for (const status of [502, 503, 504]) {
        await startConnected();
        env.routes['PATCH .*/kitchen/orders/PM-1/status'] = () => json(status, null);
        const before = gets();

        advance('PM-1');
        await settle();

        assert.match(env.alerts[0], UNCONFIRMED, String(status));
        assert.equal(gets(), before + 1, String(status));
        assert.equal(patches(), 1, String(status));
    }
});

test('14e. 5xx no PATCH e a reconsulta também falha: a faixa mantém a incerteza e não manda repetir', async () => {
    for (const failure of [() => json(500, null), () => { throw new TypeError('Failed to fetch'); }]) {
        await startConnected();
        env.routes['PATCH .*/kitchen/orders/PM-1/status'] = () => json(500, { message: 'erro' });
        env.routes[GET_ORDERS] = failure;
        const before = gets();

        advance('PM-1');
        await settle();

        assert.match(env.alerts[0], UNCONFIRMED);
        assert.equal(env.alerts.length, 1);
        assert.equal(bannerVisible(), true);
        assert.match(banner().textContent, /Não foi possível confirmar a situação dos pedidos/);
        assert.match(banner().textContent, /Recarregue a página antes de avançar/);
        assert.doesNotMatch(banner().textContent, /Tente novamente|Failed to fetch/);
        assert.equal(gets(), before + 1, 'uma reconsulta, sem insistir');
        assert.equal(patches(), 1);
        assert.equal(columnOf(dom.columns, 'PM-1'), 'RECEIVED');
    }
});

test('14f. 5xx no PATCH: a reconsulta atrasada não desfaz um estado mais novo que chegou em tempo real', async () => {
    await startConnected();
    env.routes['PATCH .*/kitchen/orders/PM-1/status'] = () => json(500, null);
    let release;
    env.routes[GET_ORDERS] = () => new Promise((resolve) => {
        release = () => resolve(json(200, [makeOrder({ orderCode: 'PM-1', status: 'PREPARING' }), makeOrder({ orderCode: 'PM-2', status: 'READY', timerState: null })]));
    });

    advance('PM-1');
    await settle();
    socket().receive(kitchenMessage({ type: 'ORDER_STATUS_CHANGED', orderCode: 'PM-1', newStatus: 'READY' }));
    await settle();
    assert.equal(columnOf(dom.columns, 'PM-1'), 'READY');

    release();
    await settle();
    assert.equal(columnOf(dom.columns, 'PM-1'), 'READY', 'a lista antiga (Preparando) não rebaixa o pedido');
    assert.deepEqual(codes(), ['PM-1', 'PM-2']);
});

test('14g. logout enquanto o PATCH está pendente e depois responde 500: nenhum alerta, nenhuma reconsulta', async () => {
    await startConnected();
    let release;
    env.routes['PATCH .*/kitchen/orders/PM-1/status'] = () => new Promise((resolve) => { release = () => resolve(json(500, null)); });
    advance('PM-1');
    await settle();
    const before = env.requests.length;

    dom.fixed['#logout-button'].click();
    release();
    await settle();

    assert.deepEqual(env.alerts, []);
    assert.equal(env.requests.length, before);
    assert.equal(columnOf(dom.columns, 'PM-1'), 'RECEIVED');
});

test('14h. recusa definitiva (400 ou 422) continua com a mensagem anterior, sem reconsulta', async () => {
    for (const status of [400, 422]) {
        await startConnected();
        env.routes['PATCH .*/kitchen/orders/PM-1/status'] = () => json(status, { message: 'transição inválida' });
        const before = gets();

        advance('PM-1');
        await settle();

        assert.deepEqual(env.alerts, ['Não foi possível atualizar o pedido. Tente novamente.']);
        assert.equal(gets(), before);
    }
});

test('15 e 16. WhatsApp: 428 continua pedindo confirmação; 503 diz que nada foi enviado; tempo esgotado diz que pode ter sido enviado', async () => {
    await startConnected();
    const notice = () => findTicket(dom.columns, 'PM-2').querySelector('[data-role="notify-status"]');
    const notify = () => findTicket(dom.columns, 'PM-2').querySelector('[data-role="notify-button"]');
    const posts = () => count('POST', /whatsapp-ready-message/);

    env.routes['POST .*whatsapp-ready-message'] = () => json(428, { message: 'pode já ter sido enviado' });
    env.confirmAnswers = [false];
    notify().click();
    await settle();
    assert.equal(env.confirms.length, 1);
    assert.equal(posts(), 1, 'sem confirmação, não reenvia');
    assert.match(notice().textContent, /Reenvio cancelado/);

    env.routes['POST .*whatsapp-ready-message'] = () => json(503, null);
    notify().click();
    await settle();
    assert.match(notice().textContent, /desativado ou indisponível. Nada foi enviado/);

    env.routes['POST .*whatsapp-ready-message'] = hang;
    notify().click();
    await settle();
    assert.equal(notify().disabled, true, 'ocupado enquanto aguarda');
    await expireRequest('whatsappNotice');

    assert.equal(posts(), 3, 'o tempo esgotado não reenvia');
    assert.match(notice().textContent, /pode ter sido enviada/);
    assert.equal(notify().disabled, false, 'o botão não fica travado');
    assert.equal(env.confirms.length, 1);
    assert.equal(requestTimers(), 0);
});

test('16b. recusa de WhatsApp sem resposta: expira, diz que o resultado é incerto e libera o botão', async () => {
    await startConnected();
    const button = () => findTicket(dom.columns, 'PM-2').querySelector('[data-role="optout-button"]');
    const status = () => findTicket(dom.columns, 'PM-2').querySelector('[data-role="optout-status"]');
    env.routes['POST .*/whatsapp-opt-out$'] = hang;
    env.confirmAnswers = [true];

    button().click();
    await settle();
    assert.equal(button().disabled, true);
    await expireRequest('whatsappOptOut');

    assert.match(status().textContent, /Não foi possível confirmar o registro/);
    assert.equal(button().disabled, false);
    assert.equal(count('POST', /whatsapp-opt-out$/), 1);
});

test('17. logout durante um PATCH: a resposta que chega depois não move o pedido, não alerta e não consulta', async () => {
    await startConnected();
    let release;
    env.routes['PATCH .*/kitchen/orders/PM-1/status'] = () => new Promise((resolve) => { release = () => resolve(json(200, makeOrder({ orderCode: 'PM-1', status: 'PREPARING' }))); });
    advance('PM-1');
    await settle();
    const before = env.requests.length;

    dom.fixed['#logout-button'].click();
    release();
    await settle();

    assert.equal(env.reloads, 1);
    assert.equal(columnOf(dom.columns, 'PM-1'), 'RECEIVED');
    assert.deepEqual(env.alerts, []);
    assert.equal(env.requests.length, before);
});

test('17b. logout durante um PATCH que depois expira: nenhum alerta e nenhuma reconsulta da sessão encerrada', async () => {
    await startConnected();
    env.routes['PATCH .*/kitchen/orders/PM-1/status'] = hang;
    advance('PM-1');
    await settle();
    const before = env.requests.length;

    dom.fixed['#logout-button'].click();
    await expireRequest('updateStatus');

    assert.deepEqual(env.alerts, []);
    assert.equal(env.requests.length, before);
});

test.after(() => { console.error = realConsoleError; });
