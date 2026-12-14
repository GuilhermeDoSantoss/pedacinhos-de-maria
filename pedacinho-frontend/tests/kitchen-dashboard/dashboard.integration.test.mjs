/**
 * Integração do dashboard.js REAL com o wsClient.js REAL, o ColumnManager REAL e o renderer REAL.
 * Só o ambiente do navegador é falso: DOM mínimo, WebSocket, fetch, localStorage e timers.
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import { installFakeDom, findTicket, columnOf, allTickets, makeOrder, FakeElement } from './fakeDom.mjs';

const dom = installFakeDom();
// C2-E3c: formulário "Registrar recusa por código do pedido" do cabeçalho (precisa existir antes do início do turno)
const optOutForm = {
    form: new FakeElement('form'), input: new FakeElement('input'), submit: new FakeElement('button'), status: new FakeElement('p'),
};
optOutForm.input.value = '';
optOutForm.status.className = 'optout-form__status hidden';
Object.assign(dom.fixed, {
    '#optout-form': optOutForm.form, '#optout-code': optOutForm.input, '#optout-submit': optOutForm.submit,
    '#optout-form-status': optOutForm.status,
});
const storage = new Map();
const env = { alerts: [], confirms: [], confirmAnswers: [], reloads: 0, sockets: [], timeouts: [], intervals: [], requests: [], routes: {} };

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
    drop() { this.readyState = 3; this.onclose?.(); }
    subscribes() { return this.sent.filter((frame) => frame.startsWith('SUBSCRIBE')); }
    connectFrame() { return this.sent.find((frame) => frame.startsWith('CONNECT')); }
}

globalThis.WebSocket = FakeWebSocket;
globalThis.window = { location: { hostname: 'localhost', reload: () => { env.reloads += 1; } }, confirm: (message) => { env.confirms.push(message); return env.confirmAnswers.shift() ?? false; } };
globalThis.alert = (message) => env.alerts.push(message);
globalThis.localStorage = { getItem: (k) => storage.get(k) ?? null, setItem: (k, v) => storage.set(k, v), removeItem: (k) => storage.delete(k) };
// K3: timers fiéis — o clearTimeout remove o timer, para que o limite de tempo de uma requisição HTTP já
// concluída não apareça como pendência ao lado do timer de reconexão do WebSocket.
let timerId = 0;
globalThis.setTimeout = (fn, ms) => { const id = ++timerId; env.timeouts.push({ id, fn, ms }); return id; };
globalThis.clearTimeout = (id) => { const i = env.timeouts.findIndex((t) => t.id === id); if (i >= 0) env.timeouts.splice(i, 1); };
globalThis.setInterval = (fn, ms) => { env.intervals.push({ fn, ms }); return env.intervals.length; };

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
const { StompClient } = await import('../../kitchen-dashboard/js/modules/wsClient.js');
void StompClient;
await import('../../kitchen-dashboard/js/dashboard.js');

const frame = (command, headers = {}, body = '') =>
    `${command}\n${Object.entries(headers).map(([k, v]) => `${k}:${v}`).join('\n')}\n\n${body}\0`;
const connected = () => frame('CONNECTED', { version: '1.2' });
const kitchenMessage = (payload) => frame('MESSAGE', { destination: '/topic/kitchen-orders', subscription: 'sub-0' }, JSON.stringify(payload));
const count = (method, pattern) => env.requests.filter((r) => r.method === method && pattern.test(r.url)).length;
const flush = () => new Promise((resolve) => setImmediate(resolve));

// O módulo é um singleton por processo: um turno só pode ser iniciado uma vez (como no navegador),
// então os cenários abaixo compartilham o mesmo turno e seguem em sequência.
let server = [makeOrder({ orderCode: 'PM-1', status: 'RECEIVED' }), makeOrder({ orderCode: 'PM-2', status: 'PREPARING' })];

test('início do turno: carrega os pedidos, conecta o WebSocket e não cria nenhum timer de READY automático', async () => {
    saveSession('jwt-test', 3600);
    env.routes['GET .*/kitchen/orders$'] = () => json(200, server);
    dom.documentHandlers.DOMContentLoaded();
    dom.fixed['#start-shift-button'].click();
    await flush(); await flush();

    assert.equal(columnOf(dom.columns, 'PM-1'), 'RECEIVED');
    assert.equal(columnOf(dom.columns, 'PM-2'), 'PREPARING');
    assert.equal(env.sockets.length, 1);
    // A automação visual de 35 minutos (que movia pedidos sozinha) não existe mais. O único setInterval permitido é a
    // ressincronização de segurança de 60 s, que só LÊ os pedidos do backend e nunca muda status por conta própria.
    assert.deepEqual(env.intervals.map((timer) => timer.ms), [60_000]);
});

test('conexão pronta: assina o tópico uma única vez, autentica o CONNECT e ressincroniza com o backend', async () => {
    const socket = env.sockets[0];
    socket.open();
    assert.match(socket.connectFrame(), /Authorization:Bearer jwt-test/);

    const before = count('GET', /kitchen\/orders$/);
    socket.receive(connected());
    await flush(); await flush();

    assert.equal(socket.subscribes().length, 1);
    assert.match(socket.subscribes()[0], /destination:\/topic\/kitchen-orders/);
    assert.equal(count('GET', /kitchen\/orders$/), before + 2, 'ressincronizou ao conectar: leitura e uma leitura de confirmação');
});

test('reconexão: não duplica a assinatura e traz do backend o que mudou enquanto estava desconectado', async () => {
    // enquanto a tela estava sem conexão: PM-1 foi entregue (saiu da lista ativa), PM-2 ficou pronto e chegou PM-3
    server = [makeOrder({ orderCode: 'PM-2', status: 'READY', timerState: null }), makeOrder({ orderCode: 'PM-3', status: 'RECEIVED' })];
    const first = env.sockets[0];
    first.drop();
    assert.equal(env.timeouts.length, 1, 'reconexão agendada');
    env.timeouts.shift().fn();
    const second = env.sockets[1];
    assert.ok(second, 'novo WebSocket criado');

    const before = count('GET', /kitchen\/orders$/);
    second.open();
    second.receive(connected());
    await flush(); await flush();

    assert.equal(second.subscribes().length, 1, 'exatamente uma assinatura após a reconexão (o cliente já reassina sozinho)');
    assert.equal(count('GET', /kitchen\/orders$/), before + 2, 'leitura e uma leitura de confirmação');
    assert.equal(columnOf(dom.columns, 'PM-1'), null, 'saiu da lista ativa');
    assert.equal(columnOf(dom.columns, 'PM-2'), 'READY', 'pedido pronto enquanto desconectado agora aparece como pronto');
    assert.equal(columnOf(dom.columns, 'PM-3'), 'RECEIVED');
    assert.equal(allTickets(dom.columns).length, 2);
});

test('PATCH de status: o ticket move com a resposta da API, sem esperar o WebSocket, e o evento seguinte não duplica', async () => {
    env.routes['PATCH .*/kitchen/orders/PM-3/status'] = () => json(200, makeOrder({ orderCode: 'PM-3', status: 'PREPARING' }));
    findTicket(dom.columns, 'PM-3').querySelector('.ticket__action').click();
    await flush(); await flush();

    assert.equal(columnOf(dom.columns, 'PM-3'), 'PREPARING', 'moveu pela resposta da API');
    const element = findTicket(dom.columns, 'PM-3');

    env.sockets[1].receive(kitchenMessage({ orderCode: 'PM-3', newStatus: 'PREPARING', updatedAt: new Date().toISOString() }));
    assert.equal(findTicket(dom.columns, 'PM-3'), element, 'o evento do WebSocket não recria o ticket');
    assert.equal(allTickets(dom.columns).length, 2);
});

test('clique duplo em avançar envia um único PATCH', async () => {
    let release;
    const gate = new Promise((resolve) => { release = resolve; });
    env.routes['PATCH .*/kitchen/orders/PM-3/status'] = async () => { await gate; return json(200, makeOrder({ orderCode: 'PM-3', status: 'READY', timerState: null })); };
    const before = count('PATCH', /PM-3\/status/);

    const button = findTicket(dom.columns, 'PM-3').querySelector('.ticket__action');
    button.click();
    button.click();
    release();
    await flush(); await flush();

    assert.equal(count('PATCH', /PM-3\/status/), before + 1);
    assert.equal(columnOf(dom.columns, 'PM-3'), 'READY');
});

test('409 no PATCH: avisa que a tela estava desatualizada e ressincroniza com o backend', async () => {
    // PM-2 foi entregue em outra tela: deixou de constar na lista ativa (RECEIVED/PREPARING/READY); PM-3 segue pronto
    server = [makeOrder({ orderCode: 'PM-3', status: 'READY', timerState: null })];
    env.routes['PATCH .*/kitchen/orders/PM-2/status'] = () => json(409, { message: 'transição inválida' });
    env.alerts.length = 0;
    const before = count('GET', /kitchen\/orders$/);

    findTicket(dom.columns, 'PM-2').querySelector('.ticket__action').click();
    await flush(); await flush(); await flush();

    assert.match(env.alerts[0], /alterado em outro lugar/);
    assert.equal(count('GET', /kitchen\/orders$/), before + 1);
    assert.equal(columnOf(dom.columns, 'PM-2'), null, 'saiu da lista ativa: some do board, como ao recarregar a página');
    assert.equal(columnOf(dom.columns, 'PM-3'), 'READY');
});

test('WhatsApp: 428 pede confirmação; recusar não reenvia; confirmar reenvia uma vez com confirmResend=true', async () => {
    const posts = [];
    const queue = [json(428, { message: 'pode já ter sido enviado (confirmResend=true)' }), json(428, { message: 'idem' }), json(204, null)];
    env.routes['POST .*whatsapp-ready-message'] = (request) => { posts.push(request.url); return queue.shift(); };
    const notice = () => findTicket(dom.columns, 'PM-3').querySelector('[data-role="notify-status"]');
    const notify = () => findTicket(dom.columns, 'PM-3').querySelector('[data-role="notify-button"]');

    env.confirmAnswers = [false];
    notify().click();
    await flush(); await flush();
    assert.equal(posts.length, 1);
    assert.equal(env.confirms.length, 1);
    assert.match(env.confirms[0], /pode já ter sido enviado/);
    assert.match(notice().textContent, /Reenvio cancelado/);
    assert.equal(notify().disabled, false, 'botão liberado');

    env.confirmAnswers = [true];
    notify().click();
    await flush(); await flush(); await flush();
    assert.equal(posts.length, 3);
    assert.ok(!posts[1].includes('confirmResend'), 'a primeira tentativa de cada clique nunca confirma');
    assert.ok(posts[2].endsWith('?confirmResend=true'));
    assert.match(notice().textContent, /aceito pelo WhatsApp/);
    assert.match(notice().textContent, /não confirma/);
    assert.ok(notice().classList.contains('ticket__notify-status--ok'));
});

test('WhatsApp: 409 não pergunta nada e mostra o conflito; falha de rede avisa que pode ter sido enviada', async () => {
    const notice = () => findTicket(dom.columns, 'PM-3').querySelector('[data-role="notify-status"]');
    const notify = () => findTicket(dom.columns, 'PM-3').querySelector('[data-role="notify-button"]');
    const confirmsBefore = env.confirms.length;

    env.routes['POST .*whatsapp-ready-message'] = () => json(409, { message: 'O aviso do pedido PM-3 já foi enviado ou está sendo enviado' });
    notify().click();
    await flush(); await flush();
    assert.equal(env.confirms.length, confirmsBefore, 'conflito não pede confirmação');
    assert.match(notice().textContent, /já foi enviado ou está sendo enviado/);
    assert.ok(notice().classList.contains('ticket__notify-status--error'));

    env.routes['POST .*whatsapp-ready-message'] = () => { throw new TypeError('Failed to fetch'); };
    notify().click();
    await flush(); await flush();
    assert.match(notice().textContent, /pode ter sido enviada/);
});

test('WhatsApp: sessão expirada (401) alerta, limpa a sessão e recarrega, sem mensagem de envio', async () => {
    env.routes['POST .*whatsapp-ready-message'] = () => json(401, { message: 'Credenciais inválidas' });
    env.alerts.length = 0;
    const reloadsBefore = env.reloads;
    const notify = findTicket(dom.columns, 'PM-3').querySelector('[data-role="notify-button"]');

    notify.click();
    await flush(); await flush();

    assert.match(env.alerts[0], /sessão expirou/);
    assert.equal(env.reloads, reloadsBefore + 1);
    assert.equal(storage.get('pedacinho_kitchen_session'), undefined);
});

test('evento CANCELLED do WebSocket remove o ticket sem quebrar o handler', async () => {
    saveSession('jwt-test', 3600);
    env.sockets[1].receive(kitchenMessage({ orderCode: 'PM-3', newStatus: 'CANCELLED', updatedAt: new Date().toISOString() }));

    assert.equal(findTicket(dom.columns, 'PM-3'), null);
});

// ---------- C2-E3c: recusa de avisos por WhatsApp na interface — valores fictícios ----------

const { optOutConfirmationText, OPT_OUT_OK, OPT_OUT_CANCELLED, OPT_OUT_UNCERTAIN, OPT_OUT_INVALID_CODE } =
    await import('../../kitchen-dashboard/js/modules/whatsappOptOut.js');

const socket = () => env.sockets.at(-1);
const optOutButtonOf = (code) => findTicket(dom.columns, code)?.querySelector('[data-role="optout-button"]') ?? null;
const optOutStatusOf = (code) => findTicket(dom.columns, code)?.querySelector('[data-role="optout-status"]') ?? null;
const notifyButtonOf = (code) => findTicket(dom.columns, code)?.querySelector('[data-role="notify-button"]') ?? null;
const optOutPosts = () => env.requests.filter((r) => r.method === 'POST' && /\/whatsapp-opt-out$/.test(r.url));
const patches = () => env.requests.filter((r) => r.method === 'PATCH').length;
const submitForm = (value) => {
    optOutForm.input.value = value;
    let prevented = false;
    for (const handler of optOutForm.form.handlers.submit ?? []) handler({ preventDefault: () => { prevented = true; } });
    return prevented;
};
const settle = async () => { for (let i = 0; i < 6; i += 1) await flush(); };
function reset() {
    env.requests.length = 0; env.confirms.length = 0; env.confirmAnswers.length = 0; env.alerts.length = 0;
    delete env.routes['POST .*/whatsapp-opt-out$'];
}
function addTicket(order) {
    socket().receive(kitchenMessage({ type: 'ORDER_CREATED', order }));
}

test('opt-out na tela: tickets com telefone ganham o botão; cancelar a confirmação não faz requisição', async () => {
    reset();
    addTicket(makeOrder({ orderCode: 'PM-OPT00001', status: 'RECEIVED' }));
    addTicket(makeOrder({ orderCode: 'PM-SEMFONE1', status: 'RECEIVED', phoneNumber: null }));
    assert.ok(optOutButtonOf('PM-OPT00001'));
    assert.equal(optOutButtonOf('PM-SEMFONE1'), null);

    env.confirmAnswers.push(false);
    optOutButtonOf('PM-OPT00001').click();
    await settle();

    assert.deepEqual(env.confirms, [optOutConfirmationText('PM-OPT00001')]);
    assert.equal(optOutPosts().length, 0);
    assert.equal(optOutStatusOf('PM-OPT00001').textContent, OPT_OUT_CANCELLED);
    assert.equal(optOutButtonOf('PM-OPT00001').disabled, false);
});

test('opt-out na tela: confirmado, um único POST com JWT; cliques repetidos são ignorados; 204 desabilita recusa e aviso', async () => {
    reset();
    addTicket(makeOrder({ orderCode: 'PM-OPT00002', status: 'RECEIVED' }));
    // o pedido fica pronto (evento do WebSocket) para ter também o botão de aviso
    socket().receive(kitchenMessage({ orderCode: 'PM-OPT00002', newStatus: 'PREPARING' }));
    socket().receive(kitchenMessage({ orderCode: 'PM-OPT00002', newStatus: 'READY' }));
    assert.ok(notifyButtonOf('PM-OPT00002'));

    let release;
    env.routes['POST .*/whatsapp-opt-out$'] = () => new Promise((resolve) => { release = () => resolve(json(204, null)); });
    env.confirmAnswers.push(true, true);
    optOutButtonOf('PM-OPT00002').click();
    await settle();
    assert.equal(optOutButtonOf('PM-OPT00002').disabled, true, 'ocupado durante a chamada');
    assert.equal(optOutButtonOf('PM-OPT00002').getAttribute('aria-busy'), 'true');
    optOutButtonOf('PM-OPT00002').click(); // clique repetido durante a chamada
    await settle();
    release();
    await settle();

    assert.equal(optOutPosts().length, 1);
    assert.equal(env.confirms.length, 1);
    assert.match(optOutPosts()[0].url, /\/orders\/PM-OPT00002\/whatsapp-opt-out$/);
    assert.equal(optOutPosts()[0].headers.Authorization, 'Bearer jwt-test');
    assert.equal(optOutStatusOf('PM-OPT00002').textContent, OPT_OUT_OK);
    assert.equal(optOutButtonOf('PM-OPT00002').disabled, true);
    assert.equal(optOutButtonOf('PM-OPT00002').getAttribute('aria-busy'), 'false');
    assert.equal(notifyButtonOf('PM-OPT00002').disabled, true);
    assert.equal(columnOf(dom.columns, 'PM-OPT00002'), 'READY', 'o status do pedido não muda');
    assert.equal(patches(), 0, 'nenhum PATCH de status');

    // o estado da sessão sobrevive à ressincronização e a um evento de entrega
    socket().receive(kitchenMessage({ orderCode: 'PM-OPT00002', newStatus: 'DELIVERED' }));
    assert.equal(columnOf(dom.columns, 'PM-OPT00002'), 'DELIVERED');
    assert.equal(optOutButtonOf('PM-OPT00002').disabled, true);
    assert.equal(optOutButtonOf('PM-OPT00002').textContent, 'Recusa registrada');
});

test('opt-out na tela: 404 e 422 mostram a mensagem; 500 e falha de rede dizem que o resultado é incerto e permitem repetir', async () => {
    addTicket(makeOrder({ orderCode: 'PM-OPT00003', status: 'PREPARING' }));
    const cases = [
        [() => json(404, { status: 404, message: 'Pedido não encontrado' }), /não encontrado/i],
        [() => json(422, { status: 422, message: 'Pedido PM-OPT00003 não possui telefone de contato válido cadastrado' }),
            /não possui telefone de contato válido/],
        [() => json(500, { status: 500, message: 'Ocorreu um erro inesperado.' }), new RegExp(OPT_OUT_UNCERTAIN)],
        [() => { throw new TypeError('Failed to fetch'); }, new RegExp(OPT_OUT_UNCERTAIN)],
    ];
    for (const [respond, expected] of cases) {
        reset();
        env.routes['POST .*/whatsapp-opt-out$'] = respond;
        env.confirmAnswers.push(true);
        optOutButtonOf('PM-OPT00003').click();
        await settle();

        assert.equal(optOutPosts().length, 1);
        assert.match(optOutStatusOf('PM-OPT00003').textContent, expected);
        assert.doesNotMatch(optOutStatusOf('PM-OPT00003').textContent, /^Recusa registrada/);
        assert.equal(optOutButtonOf('PM-OPT00003').disabled, false, 'nova tentativa permitida');
    }
});

test('opt-out na tela: 403 usa o tratamento de sessão existente e não mostra sucesso', async () => {
    reset();
    addTicket(makeOrder({ orderCode: 'PM-OPT00004', status: 'RECEIVED' }));
    env.routes['POST .*/whatsapp-opt-out$'] = () => json(403, { status: 403, message: 'Forbidden' });
    env.confirmAnswers.push(true);
    optOutButtonOf('PM-OPT00004').click();
    await settle();

    assert.deepEqual(env.alerts, ['Você não tem permissão para essa ação.']);
    assert.ok(optOutStatusOf('PM-OPT00004').classList.contains('hidden'));
    assert.equal(optOutButtonOf('PM-OPT00004').disabled, false);
});

test('formulário por código: vazio ou inválido não faz requisição nem pergunta; mostra a orientação', async () => {
    reset();
    for (const value of ['', '   ', 'PM A/B', '../admin']) {
        assert.equal(submitForm(value), true, 'o envio nativo do formulário é impedido');
        await settle();
        assert.equal(optOutForm.status.textContent, OPT_OUT_INVALID_CODE);
        assert.ok(!optOutForm.status.classList.contains('hidden'));
    }
    assert.equal(optOutPosts().length, 0);
    assert.equal(env.confirms.length, 0);
});

test('formulário por código: pedido cancelado ou fora do quadro é registrado com o mesmo fluxo e o código normalizado', async () => {
    reset();
    env.routes['POST .*/whatsapp-opt-out$'] = () => json(204, null);
    env.confirmAnswers.push(false);
    submitForm('pm-cncx2345');
    await settle();
    assert.equal(optOutPosts().length, 0, 'cancelado: nada enviado');
    assert.equal(optOutForm.status.textContent, OPT_OUT_CANCELLED);

    env.confirmAnswers.push(true);
    submitForm('  pm-cncx2345 ');
    await settle();

    assert.equal(optOutPosts().length, 1);
    assert.match(optOutPosts()[0].url, /\/orders\/PM-CNCX2345\/whatsapp-opt-out$/);
    assert.equal(env.confirms.at(-1), optOutConfirmationText('PM-CNCX2345'));
    assert.equal(optOutForm.status.textContent, OPT_OUT_OK);
    assert.equal(optOutForm.input.value, '', 'o campo é limpo depois do registro');
    assert.equal(optOutForm.submit.disabled, false);
    assert.equal(findTicket(dom.columns, 'PM-CNCX2345'), null, 'nada é criado no quadro');
    assert.equal(patches(), 0);
});

test('formulário por código: erros aparecem no formulário e o campo é mantido para corrigir ou repetir', async () => {
    reset();
    env.routes['POST .*/whatsapp-opt-out$'] = () => json(404, { status: 404, message: 'Pedido não encontrado' });
    env.confirmAnswers.push(true);
    submitForm('PM-NAOEXIS2');
    await settle();
    assert.match(optOutForm.status.textContent, /não encontrado/i);
    assert.equal(optOutForm.input.value, 'PM-NAOEXIS2');

    reset();
    env.routes['POST .*/whatsapp-opt-out$'] = () => { throw new TypeError('Failed to fetch'); };
    env.confirmAnswers.push(true);
    submitForm('PM-NAOEXIS2');
    await settle();
    assert.equal(optOutForm.status.textContent, OPT_OUT_UNCERTAIN);
    assert.equal(optOutForm.submit.disabled, false);
});

// códigos no alfabeto atual (sem I, L, O, 0 e 1), para valer a conversão para maiúsculas
test('formulário por código de um pedido que está no quadro também marca o ticket', async () => {
    reset();
    addTicket(makeOrder({ orderCode: 'PM-RSTW2345', status: 'RECEIVED' }));
    env.routes['POST .*/whatsapp-opt-out$'] = () => json(204, null);
    env.confirmAnswers.push(true);
    submitForm('pm-rstw2345');
    await settle();

    assert.equal(optOutForm.status.textContent, OPT_OUT_OK);
    assert.equal(optOutButtonOf('PM-RSTW2345').disabled, true);
    assert.equal(optOutStatusOf('PM-RSTW2345').textContent, OPT_OUT_OK);
});

test('formulário por código: mensagem da API com HTML vira texto', async () => {
    reset();
    env.routes['POST .*/whatsapp-opt-out$'] = () => json(422, { status: 422, message: '<img src=x onerror="alert(1)">' });
    env.confirmAnswers.push(true);
    submitForm('PM-HTML2345');
    await settle();
    assert.equal(optOutForm.status.textContent, '<img src=x onerror="alert(1)">');
    assert.ok(optOutForm.status.children.every((child) => !(child instanceof FakeElement)));
});
