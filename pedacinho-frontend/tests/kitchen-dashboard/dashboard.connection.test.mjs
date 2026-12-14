/**
 * K1 — queda e recuperação do WebSocket na cozinha: dashboard.js, wsClient.js, ColumnManager e renderer REAIS.
 * Só o navegador é falso (DOM mínimo, WebSocket, fetch, localStorage, timers e relógio). Cada cenário começa um
 * turno novo, com uma instância nova do dashboard.js. Valores fictícios.
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import { installFakeDom, findTicket, columnOf, allTickets, makeOrder, FakeElement } from './fakeDom.mjs';

const storage = new Map();
const env = { alerts: [], reloads: 0, sockets: [], timeouts: [], intervals: [], requests: [], routes: {}, skew: 0 };
let dom;
let server;
let scenario = 0;

class FakeWebSocket {
    static OPEN = 1;

    constructor(url) {
        this.url = url;
        this.readyState = 1;
        this.sent = [];
        env.sockets.push(this);
    }

    send(frame) { this.sent.push(frame); }
    close() { this.readyState = 3; }
    open() { this.onopen?.(); }
    receive(frame) { this.onmessage?.({ data: frame }); }
    error() { this.onerror?.({ type: 'error' }); }
    drop() { this.readyState = 3; this.onclose?.(); }
    subscribes() { return this.sent.filter((frame) => frame.startsWith('SUBSCRIBE')); }
    connectFrame() { return this.sent.find((frame) => frame.startsWith('CONNECT')); }
}

globalThis.WebSocket = FakeWebSocket;
globalThis.window = { location: { hostname: 'localhost', reload: () => { env.reloads += 1; } }, confirm: () => false };
globalThis.alert = (message) => env.alerts.push(message);
globalThis.localStorage = { getItem: (k) => storage.get(k) ?? null, setItem: (k, v) => storage.set(k, v), removeItem: (k) => storage.delete(k) };
// K3: timers fiéis — o clearTimeout remove o timer, para que o limite de tempo de uma requisição HTTP já
// concluída não apareça como pendência ao lado do timer de reconexão do WebSocket.
let timerId = 0;
globalThis.setTimeout = (fn, ms) => { const id = ++timerId; env.timeouts.push({ id, fn, ms }); return id; };
globalThis.clearTimeout = (id) => { const i = env.timeouts.findIndex((t) => t.id === id); if (i >= 0) env.timeouts.splice(i, 1); };
// Ressincronização de segurança (setInterval): capturada para o teste disparar o ciclo na hora que quiser.
globalThis.setInterval = (fn, ms) => { const id = ++timerId; env.intervals.push({ id, fn, ms }); return id; };
globalThis.clearInterval = (id) => { const i = env.intervals.findIndex((t) => t.id === id); if (i >= 0) env.intervals.splice(i, 1); };
const realNow = Date.now.bind(Date);
Date.now = () => realNow() + env.skew;
const realConsoleError = console.error;
console.error = () => {}; // o dashboard registra as falhas simuladas; o teste confere a TELA, não o console

const json = (status, body) => ({ ok: status >= 200 && status < 300, status, json: async () => body });
globalThis.fetch = async (url, options = {}) => {
    const request = { url, method: options.method ?? 'GET', headers: options.headers ?? {} };
    env.requests.push(request);
    for (const [pattern, handler] of Object.entries(env.routes)) {
        if ((request.method + ' ' + url).match(new RegExp(pattern))) return handler(request);
    }
    throw new Error(`rota não prevista no teste: ${request.method} ${url}`);
};

const { saveSession } = await import('../../kitchen-dashboard/js/auth/session.js');

const CONNECTED = 'CONNECTED\nversion:1.2\n\n\0';
const kitchenMessage = (payload) => `MESSAGE\ndestination:/topic/kitchen-orders\nsubscription:sub-0\n\n${JSON.stringify(payload)}\0`;
const flush = () => new Promise((resolve) => setImmediate(resolve));
const settle = async () => { for (let i = 0; i < 6; i += 1) await flush(); };
const socket = () => env.sockets.at(-1);
const gets = () => env.requests.filter((r) => r.method === 'GET' && /kitchen\/orders$/.test(r.url)).length;
const banner = () => dom.fixed['#board-error'];
const bannerVisible = () => !banner().classList.contains('hidden');
const codes = () => allTickets(dom.columns).map((ticket) => ticket.dataset.orderCode).sort();
const runTimer = () => env.timeouts.shift().fn();
const LOST = /Conexão com a cozinha interrompida/;

/** Página nova: DOM, sessão e ambiente zerados, e uma instância nova do dashboard.js. */
async function loadPage({ session = true } = {}) {
    dom = installFakeDom();
    Object.assign(dom.fixed, {
        '#optout-form': new FakeElement('form'), '#optout-code': new FakeElement('input'),
        '#optout-submit': new FakeElement('button'), '#optout-form-status': new FakeElement('p'),
        // tela de login (authGate.js), usada no cenário sem sessão
        '#login-form': new FakeElement('form'), '#register-form': new FakeElement('form'),
        '#show-register-button': new FakeElement('button'), '#show-login-button': new FakeElement('button'),
        '#back-to-login-button': new FakeElement('button'),
        // K4: campos e botões que o authGate.js localiza e habilita ao inicializar
        '#login-email': new FakeElement('input'), '#login-password': new FakeElement('input'), '#login-submit': new FakeElement('button'),
        '#register-name': new FakeElement('input'), '#register-email': new FakeElement('input'),
        '#register-password': new FakeElement('input'), '#register-submit': new FakeElement('button'),
    });
    env.alerts.length = 0; env.sockets.length = 0; env.timeouts.length = 0; env.intervals.length = 0; env.requests.length = 0;
    env.reloads = 0; env.skew = 0; env.routes = {};
    storage.clear();
    if (session) saveSession('jwt-test', 3600);
    server = [makeOrder({ orderCode: 'PM-1', status: 'RECEIVED' }), makeOrder({ orderCode: 'PM-2', status: 'PREPARING' })];
    env.routes['GET .*/kitchen/orders$'] = () => json(200, server);
    scenario += 1;
    await import(`../../kitchen-dashboard/js/dashboard.js?k1=${scenario}`);
    dom.documentHandlers.DOMContentLoaded();
}

/** Turno iniciado, pedidos carregados e o primeiro WebSocket criado (ainda sem CONNECTED). */
async function startShift() {
    await loadPage();
    dom.fixed['#start-shift-button'].click();
    await settle();
}

/** Turno iniciado e conexão em tempo real estabelecida e sincronizada. */
async function startConnected() {
    await startShift();
    socket().open();
    socket().receive(CONNECTED);
    await settle();
    env.skew += 60_000; // conexão estável
}

async function reconnect() {
    runTimer();
    socket().open();
    socket().receive(CONNECTED);
    await settle();
    env.skew += 60_000;
}

test('1. conexão inicial bem-sucedida: nenhum aviso, uma assinatura, pedidos no quadro', async () => {
    await startConnected();

    assert.equal(bannerVisible(), false);
    assert.equal(socket().subscribes().length, 1);
    assert.match(socket().connectFrame(), /Authorization:Bearer jwt-test/);
    assert.deepEqual(codes(), ['PM-1', 'PM-2']);
    assert.equal(env.timeouts.length, 0);
});

test('2. conexão inicial indisponível: o aviso aparece e os pedidos já carregados continuam na tela', async () => {
    await startShift();
    assert.equal(bannerVisible(), false, 'antes de qualquer falha não há aviso');

    socket().error();
    socket().drop();

    assert.equal(bannerVisible(), true);
    assert.match(banner().textContent, LOST);
    assert.match(banner().textContent, /reconectar/i);
    assert.deepEqual(codes(), ['PM-1', 'PM-2']);
    assert.equal(env.timeouts.length, 1);

    await reconnect();
    assert.equal(bannerVisible(), false, 'conectou e sincronizou: o aviso sai');
});

test('3 e 6. fechamento inesperado: o aviso fica visível durante toda a desconexão e a lista não é apagada', async () => {
    await startConnected();
    socket().drop();

    assert.equal(bannerVisible(), true);
    assert.match(banner().textContent, LOST);
    assert.deepEqual(codes(), ['PM-1', 'PM-2']);

    runTimer(); // nova tentativa, que também falha
    socket().error();
    socket().drop();
    assert.equal(bannerVisible(), true);
    assert.match(banner().textContent, LOST);
    assert.deepEqual(codes(), ['PM-1', 'PM-2']);
});

test('4. erro de transporte, mesmo sem fechamento, já mostra o aviso', async () => {
    await startConnected();
    socket().error();

    assert.equal(bannerVisible(), true);
    assert.match(banner().textContent, LOST);
});

test('5, 7, 9 e 10. reconexão: o aviso só sai depois da ressincronização, que traz os pedidos perdidos sem duplicar', async () => {
    await startConnected();
    socket().drop();
    // enquanto a cozinha estava sem conexão: chegou PM-3 e PM-2 ficou pronto em outra tela
    server = [makeOrder({ orderCode: 'PM-1', status: 'RECEIVED' }), makeOrder({ orderCode: 'PM-2', status: 'READY', timerState: null }),
        makeOrder({ orderCode: 'PM-3', status: 'RECEIVED' })];
    let release;
    const gate = new Promise((resolve) => { release = resolve; });
    env.routes['GET .*/kitchen/orders$'] = async () => { await gate; return json(200, server); };
    const before = gets();

    runTimer();
    socket().open();
    assert.equal(bannerVisible(), true, 'socket aberto ainda não é conexão STOMP');
    socket().receive(CONNECTED);
    await settle();
    assert.equal(gets(), before + 1, 'consultou o backend ao reconectar');
    assert.equal(bannerVisible(), true, 'conectado, mas ainda sem a resposta da ressincronização: o aviso continua');
    assert.equal(columnOf(dom.columns, 'PM-3'), null);

    release();
    await settle();
    assert.equal(bannerVisible(), false);
    assert.equal(columnOf(dom.columns, 'PM-3'), 'RECEIVED', 'pedido criado durante a queda foi recuperado');
    assert.equal(columnOf(dom.columns, 'PM-2'), 'READY');
    assert.deepEqual(codes(), ['PM-1', 'PM-2', 'PM-3'], 'sem duplicatas');
    assert.equal(socket().subscribes().length, 1);

    // o evento em tempo real do mesmo pedido, chegando depois, não duplica
    socket().receive(kitchenMessage({ type: 'ORDER_CREATED', order: makeOrder({ orderCode: 'PM-3', status: 'RECEIVED' }) }));
    assert.deepEqual(codes(), ['PM-1', 'PM-2', 'PM-3']);
});

test('8. WebSocket voltou mas a consulta HTTP falhou: a tela continua avisando que não está atualizada', async () => {
    await startConnected();
    socket().drop();
    env.routes['GET .*/kitchen/orders$'] = () => json(500, { message: 'erro' });

    await reconnect();
    assert.equal(bannerVisible(), true);
    assert.match(banner().textContent, /Não foi possível atualizar os pedidos/);
    assert.deepEqual(codes(), ['PM-1', 'PM-2'], 'a lista exibida é mantida');
    assert.equal(env.timeouts.length, 0, 'a falha HTTP não cria nova tentativa em loop');

    // a próxima reconexão bem-sucedida, com a consulta funcionando, limpa o aviso
    env.routes['GET .*/kitchen/orders$'] = () => json(200, server);
    socket().drop();
    assert.match(banner().textContent, LOST);
    await reconnect();
    assert.equal(bannerVisible(), false);
});

test('8b. uma ressincronização bem-sucedida DURANTE a queda (409 no PATCH) não apaga o aviso de conexão', async () => {
    await startConnected();
    socket().drop();
    env.routes['PATCH .*/kitchen/orders/PM-1/status'] = () => json(409, { message: 'transição inválida' });

    findTicket(dom.columns, 'PM-1').querySelector('.ticket__action').click();
    await settle();

    assert.match(env.alerts[0], /alterado em outro lugar/);
    assert.equal(bannerVisible(), true);
    assert.match(banner().textContent, LOST);
});

test('11 e 12. várias quedas e reconexões: uma assinatura por conexão, leitura e confirmação por reconexão, nenhum ticket duplicado', async () => {
    await startConnected();
    const before = gets();

    for (let i = 0; i < 3; i += 1) {
        socket().drop();
        assert.equal(bannerVisible(), true);
        assert.equal(env.timeouts.length, 1, 'uma única reconexão pendente');
        await reconnect();
        assert.equal(bannerVisible(), false);
        assert.equal(socket().subscribes().length, 1);
    }

    assert.equal(env.sockets.length, 4);
    assert.equal(gets(), before + 6, 'por reconexão: a leitura e UMA leitura de confirmação (cenário 23), nada além');
    assert.deepEqual(codes(), ['PM-1', 'PM-2']);

    socket().receive(kitchenMessage({ type: 'ORDER_CREATED', order: makeOrder({ orderCode: 'PM-9', status: 'RECEIVED' }) }));
    assert.equal(allTickets(dom.columns).filter((t) => t.dataset.orderCode === 'PM-9').length, 1, 'evento entregue uma única vez');
});

test('13. logout durante a reconexão: nada reconecta, nada consulta e a sessão antiga não mexe mais na tela', async () => {
    await startConnected();
    socket().drop();
    const old = socket();
    const requestsBefore = env.requests.length;
    assert.equal(env.timeouts.length, 1, 'a reconexão estava agendada');
    const scheduledReconnect = env.timeouts[0].fn;

    dom.fixed['#logout-button'].click();
    assert.equal(env.reloads, 1);
    assert.equal(storage.get('pedacinho_kitchen_session'), undefined);

    assert.equal(env.timeouts.length, 0, 'o logout cancela a reconexão agendada');
    scheduledReconnect(); // e, mesmo que o timer disparasse (cancelamento perdido), nada reconecta
    assert.equal(env.sockets.length, 1, 'nenhum WebSocket novo depois do logout');

    old.open();
    old.receive(CONNECTED);
    old.receive(kitchenMessage({ type: 'ORDER_CREATED', order: makeOrder({ orderCode: 'PM-7', status: 'RECEIVED' }) }));
    await settle();
    assert.equal(env.requests.length, requestsBefore, 'nenhuma requisição da sessão encerrada');
    assert.equal(columnOf(dom.columns, 'PM-7'), null);
    assert.deepEqual(env.alerts, []);
});

test('13b. tela de login (sem sessão): não conecta o WebSocket e não mostra aviso de reconexão', async () => {
    await loadPage({ session: false });
    await settle();

    assert.equal(env.sockets.length, 0);
    assert.equal(bannerVisible(), false);
    assert.equal(dom.fixed['#auth-gate'].classList.contains('hidden'), false);
});

test('14. sessão expirada durante a queda: não reconecta com token vencido; avisa uma vez e volta ao login', async () => {
    await startConnected();
    env.skew += 3_601_000; // o JWT de 1 hora venceu
    const requestsBefore = env.requests.length;

    socket().error();
    socket().drop();

    assert.equal(env.alerts.length, 1, 'um único aviso, mesmo com erro e fechamento');
    assert.match(env.alerts[0], /sessão expirou/);
    assert.equal(env.reloads, 1);
    assert.equal(storage.get('pedacinho_kitchen_session'), undefined);

    if (env.timeouts.length) runTimer();
    assert.equal(env.sockets.length, 1, 'nenhuma reconexão com a sessão vencida');
    assert.equal(env.requests.length, requestsBefore);
});

test('15. resposta atrasada de uma sessão encerrada não reconstrói o quadro', async () => {
    await startConnected();
    let release;
    const gate = new Promise((resolve) => { release = resolve; });
    env.routes['GET .*/kitchen/orders$'] = async () => { await gate; return json(200, [makeOrder({ orderCode: 'PM-8', status: 'RECEIVED' })]); };
    socket().drop();
    runTimer();
    socket().open();
    socket().receive(CONNECTED); // ressincronização em andamento
    await settle();

    dom.fixed['#logout-button'].click();
    const shown = codes();
    const bannerBefore = banner().textContent;
    release();
    await settle();

    assert.deepEqual(codes(), shown);
    assert.equal(columnOf(dom.columns, 'PM-8'), null);
    assert.equal(banner().textContent, bannerBefore);
});

test('16. respostas e eventos antigos não desfazem um estado mais recente', async () => {
    await startConnected();

    // evento atrasado do WebSocket com status anterior ao exibido
    socket().receive(kitchenMessage({ orderCode: 'PM-2', newStatus: 'RECEIVED', updatedAt: new Date().toISOString() }));
    assert.equal(columnOf(dom.columns, 'PM-2'), 'PREPARING');

    // duas ressincronizações sobrepostas: a mais antiga responde por último, com uma lista já ultrapassada
    const stale = [makeOrder({ orderCode: 'PM-1', status: 'RECEIVED' }), makeOrder({ orderCode: 'PM-2', status: 'PREPARING' })];
    const fresh = [makeOrder({ orderCode: 'PM-2', status: 'READY', timerState: null })]; // PM-1 já foi entregue
    let releaseStale;
    const gate = new Promise((resolve) => { releaseStale = resolve; });
    env.routes['GET .*/kitchen/orders$'] = async () => { await gate; return json(200, stale); };
    socket().drop();
    runTimer();
    socket().open();
    socket().receive(CONNECTED); // 1ª ressincronização, presa
    await settle();

    env.routes['GET .*/kitchen/orders$'] = () => json(200, fresh);
    env.skew += 60_000;
    socket().drop();
    await reconnect(); // 2ª ressincronização, concluída
    assert.equal(columnOf(dom.columns, 'PM-1'), null);
    assert.equal(columnOf(dom.columns, 'PM-2'), 'READY');
    assert.equal(bannerVisible(), false);

    releaseStale();
    await settle();
    assert.equal(columnOf(dom.columns, 'PM-1'), null, 'a resposta antiga não traz de volta um pedido já entregue');
    assert.equal(columnOf(dom.columns, 'PM-2'), 'READY');
    assert.equal(bannerVisible(), false);
});

test('17. falha persistente: o aviso permanece, a espera cresce até 30 s e nenhuma consulta HTTP é disparada em loop', async () => {
    await startConnected();
    const before = gets();
    socket().drop();
    const delays = [];

    for (let i = 0; i < 8; i += 1) {
        assert.equal(env.timeouts.length, 1);
        delays.push(env.timeouts[0].ms);
        runTimer();
        socket().error();
        socket().drop();
        assert.match(banner().textContent, LOST);
    }

    assert.deepEqual(delays, [1000, 2000, 4000, 8000, 16000, 30000, 30000, 30000]);
    assert.equal(gets(), before, 'sem conexão não há consulta repetida ao backend');
    assert.equal(env.sockets.length, 9);
    assert.deepEqual(env.alerts, []);
    assert.deepEqual(codes(), ['PM-1', 'PM-2']);
});

test('18. atualização de status preservada: funciona durante a queda e depois da recuperação', async () => {
    await startConnected();
    socket().drop();
    env.routes['PATCH .*/kitchen/orders/PM-1/status'] = () => json(200, makeOrder({ orderCode: 'PM-1', status: 'PREPARING' }));

    findTicket(dom.columns, 'PM-1').querySelector('.ticket__action').click();
    await settle();
    assert.equal(columnOf(dom.columns, 'PM-1'), 'PREPARING', 'o PATCH é HTTP e segue funcionando');
    assert.match(banner().textContent, LOST, 'e o aviso de conexão continua');

    server = [makeOrder({ orderCode: 'PM-1', status: 'PREPARING' }), makeOrder({ orderCode: 'PM-2', status: 'PREPARING' })];
    await reconnect();
    assert.equal(bannerVisible(), false);
    assert.equal(columnOf(dom.columns, 'PM-1'), 'PREPARING');

    env.routes['PATCH .*/kitchen/orders/PM-2/status'] = () => json(200, makeOrder({ orderCode: 'PM-2', status: 'READY', timerState: null }));
    findTicket(dom.columns, 'PM-2').querySelector('.ticket__action').click();
    await settle();
    assert.equal(columnOf(dom.columns, 'PM-2'), 'READY');
    assert.equal(allTickets(dom.columns).length, 2);
});

test.after(() => { console.error = realConsoleError; });

// ---------- Ressincronização de segurança (pedido gravado cujo aviso por WebSocket se perdeu) ----------

const safetyTick = async () => { env.intervals[0].fn(); await settle(); };

test('19. aviso perdido: um pedido de balcão que não chegou pelo WebSocket aparece na ressincronização periódica', async () => {
    await startConnected();
    assert.equal(env.intervals.length, 1, 'um único ciclo de segurança por turno');
    assert.equal(env.intervals[0].ms, 60_000);
    const before = gets();

    server.push(makeOrder({ orderCode: 'PM-BALCAO', status: 'RECEIVED' })); // gravado, mas nenhum MESSAGE chegou
    await safetyTick();

    assert.equal(gets(), before + 1, 'uma consulta por ciclo');
    assert.deepEqual(codes(), ['PM-1', 'PM-2', 'PM-BALCAO']);
    assert.equal(bannerVisible(), false);

    await safetyTick();
    assert.deepEqual(codes(), ['PM-1', 'PM-2', 'PM-BALCAO'], 'sem ticket duplicado no ciclo seguinte');
});

test('20. durante a queda o ciclo de segurança não consulta: a reconexão já ressincroniza', async () => {
    await startConnected();
    socket().drop();
    const before = gets();

    await safetyTick();

    assert.equal(gets(), before, 'nenhuma consulta em paralelo à reconexão');
    assert.equal(bannerVisible(), true);
});

test('21. sessão vencida: o ciclo de segurança não consulta com token vencido; avisa uma vez e volta ao login', async () => {
    await startConnected();
    const before = gets();
    env.skew += 3_700_000; // passou 1 h: o JWT local venceu

    await safetyTick();

    assert.equal(gets(), before);
    assert.equal(env.alerts.length, 1);
    assert.match(env.alerts[0], /sessão expirou/i);
    assert.equal(env.reloads, 1);
    assert.equal(env.intervals.length, 0, 'ciclo encerrado junto com a sessão');
});

test('22. logout encerra o ciclo de segurança', async () => {
    await startConnected();
    dom.fixed['#logout-button'].click();
    assert.equal(env.intervals.length, 0);
});


// ---------- Leitura de confirmação (pedido liberado entre a primeira leitura e a assinatura ficar ativa) ----------
//
// O painel envia o SUBSCRIBE e, em seguida, lê GET /kitchen/orders. O backend pode responder a leitura ANTES de
// registrar a assinatura (são conexões diferentes). Um pedido liberado nesse intervalo não está na lista lida nem
// chega pelo WebSocket: sem uma segunda leitura, só apareceria no ciclo de 60 s. Reproduzido no E2E local com o
// pedido online pago no instante em que a cozinha entra (1 falha em 12 repetições).

/** A leitura feita logo após o CONNECTED devolve a lista de ANTES do pedido; o pedido é liberado em seguida, sem MESSAGE. */
function orderReleasedRightAfterFirstRead(orderCode) {
    let released = false;
    env.routes['GET .*/kitchen/orders$'] = () => {
        const snapshot = json(200, [...server]);
        if (!released) { released = true; server.push(makeOrder({ orderCode, status: 'RECEIVED' })); }
        return snapshot;
    };
}

test('23. pedido liberado entre a primeira leitura e a assinatura aparece na leitura de confirmação, sem esperar o ciclo de 60 s', async () => {
    await startShift();
    orderReleasedRightAfterFirstRead('PM-PAGO');
    const before = gets();

    socket().open();
    socket().receive(CONNECTED);
    await settle();

    assert.deepEqual(codes(), ['PM-1', 'PM-2', 'PM-PAGO'], 'o pedido pago está no quadro sem nenhum MESSAGE e sem o ciclo de segurança');
    assert.equal(gets(), before + 2, 'a leitura da conexão e UMA leitura de confirmação');
    assert.equal(bannerVisible(), false);
    assert.equal(env.timeouts.length, 0, 'a confirmação não agenda nada');

    await settle();
    assert.equal(gets(), before + 2, 'não vira um loop de consultas');
});

test('24. a reconexão também faz a leitura de confirmação', async () => {
    await startConnected();
    socket().drop();
    assert.equal(bannerVisible(), true);
    orderReleasedRightAfterFirstRead('PM-NA-VOLTA');
    const before = gets();

    await reconnect();

    assert.deepEqual(codes(), ['PM-1', 'PM-2', 'PM-NA-VOLTA']);
    assert.equal(gets(), before + 2);
    assert.equal(bannerVisible(), false, 'o aviso sai quando a primeira leitura termina, sem esperar a confirmação');
});

test('25. se a primeira leitura falha, não há leitura de confirmação (nenhuma consulta em loop)', async () => {
    await startShift();
    env.routes['GET .*/kitchen/orders$'] = () => json(503, {});
    const before = gets();

    socket().open();
    socket().receive(CONNECTED);
    await settle();

    assert.equal(gets(), before + 1, 'uma tentativa só; o ciclo de segurança e a reconexão cuidam do resto');
});

test('26. o logout durante a primeira leitura cancela a confirmação', async () => {
    await startShift();
    let release;
    env.routes['GET .*/kitchen/orders$'] = () => new Promise((resolve) => { release = () => resolve(json(200, server)); });
    const before = gets();
    socket().open();
    socket().receive(CONNECTED);
    await settle();
    assert.equal(gets(), before + 1);

    dom.fixed['#logout-button'].click();
    release();
    await settle();

    assert.equal(gets(), before + 1, 'sessão encerrada: nenhuma leitura a mais');
});
