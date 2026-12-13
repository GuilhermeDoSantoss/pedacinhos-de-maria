/**
 * A1 — o Admin de ponta a ponta: app.js, adminGate.js, usersView.js, usersApi.js, authApi.js e session.js REAIS.
 * Só o navegador é falso (DOM mínimo, fetch, localStorage, timers). Cada cenário é uma página nova. Dados fictícios.
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import { installFakeDom, makeUser, LOGIN_CONTROLS } from './fakeDom.mjs';

const storage = new Map();
const env = { requests: [], routes: {}, timeouts: [], confirms: [], confirmAnswers: [], reloads: 0 };
let dom;
let scenario = 0;
let timerId = 0;

globalThis.window = {
    location: { hostname: 'localhost', reload: () => { env.reloads += 1; } },
    confirm: (message) => { env.confirms.push(message); return env.confirmAnswers.shift() ?? false; },
};
globalThis.localStorage = { getItem: (k) => storage.get(k) ?? null, setItem: (k, v) => storage.set(k, v), removeItem: (k) => storage.delete(k) };
globalThis.setTimeout = (fn, ms) => { const id = ++timerId; env.timeouts.push({ id, fn, ms }); return id; };
globalThis.clearTimeout = (id) => { const i = env.timeouts.findIndex((t) => t.id === id); if (i >= 0) env.timeouts.splice(i, 1); };

const json = (status, body) => ({ ok: status >= 200 && status < 300, status, json: async () => body });
/** Nunca responde; rejeita com AbortError quando cancelada, como o fetch real. */
const hang = (request) => new Promise((resolve, reject) => {
    request.signal?.addEventListener('abort', () => reject(new DOMException('The operation was aborted.', 'AbortError')));
});
const networkDown = () => { throw new TypeError('Failed to fetch'); };
globalThis.fetch = async (url, options = {}) => {
    const request = { url: String(url), method: options.method ?? 'GET', headers: options.headers ?? {}, body: options.body, signal: options.signal };
    env.requests.push(request);
    for (const [pattern, handler] of Object.entries(env.routes)) {
        if (`${request.method} ${request.url}`.match(new RegExp(pattern))) return handler(request);
    }
    throw new Error(`rota não prevista no teste: ${request.method} ${request.url}`);
};

const { saveSession } = await import('../../admin/js/session.js');
const { REQUEST_TIMEOUTS_MS } = await import('../../admin/js/usersApi.js');

const SESSION_KEY = 'pedacinho_admin_session';
const LOGIN = 'POST .*/auth/login$';
const USERS = 'GET .*/admin/users';
const APPROVE = 'PATCH .*/approve$';
const REJECT = 'PATCH .*/reject$';
const flush = () => new Promise((resolve) => setImmediate(resolve));
const settle = async () => { for (let i = 0; i < 6; i += 1) await flush(); };
const count = (method, pattern) => env.requests.filter((r) => r.method === method && pattern.test(r.url)).length;
const logins = () => count('POST', /auth\/login$/);
const lists = () => count('GET', /admin\/users/);
const writes = () => count('PATCH', /admin\/users/);
const visible = (selector) => !dom.fixed[selector].classList.contains('hidden');
const text = (selector) => dom.fixed[selector].textContent;
const cards = () => dom.fixed['#users-list'].byClass('user-card');
const names = () => cards().map((card) => card.byClass('user-card__name')[0].textContent);
const button = (kind, index = 0) => dom.fixed['#users-list'].byClass(`btn--${kind}`)[index];
const badge = (index = 0) => cards()[index].descendants().find((el) => el.className.startsWith('status-badge')).textContent;

let server;
async function loadPage({ session = true, initialize = true } = {}) {
    dom = installFakeDom();
    env.requests.length = 0; env.timeouts.length = 0; env.confirms.length = 0; env.confirmAnswers.length = 0; env.reloads = 0;
    storage.clear();
    if (session) saveSession('jwt-ficticio', 3600);
    server = [makeUser({ id: 'u-1', name: 'Ana Fictícia' }), makeUser({ id: 'u-2', name: 'Bruno Fictício', status: 'APPROVED' })];
    env.routes = {
        [LOGIN]: () => json(200, { token: 'jwt-novo', type: 'Bearer', expiresIn: 3600 }),
        [USERS]: () => json(200, server),
    };
    scenario += 1;
    await import(`../../admin/js/app.js?a1=${scenario}`);
    if (initialize) dom.ready();
    await settle();
}
const loginControlsDisabled = () => LOGIN_CONTROLS.map((selector) => dom.fixed[selector].disabled);
/** Enter num campo ou clique em "Entrar": o navegador só envia o formulário se o botão de envio estiver habilitado. */
async function userSubmits(how) {
    if (dom.fixed['#login-submit'].disabled) return null;
    if (how === 'click') dom.fixed['#login-submit'].dispatch('click');
    const event = dom.fixed['#login-form'].dispatch('submit');
    await settle();
    return event;
}
async function submitLogin(email = 'dona@exemplo.test', password = 'senha-ficticia') {
    dom.fixed['#login-email'].value = email;
    dom.fixed['#login-password'].value = password;
    const event = dom.fixed['#login-form'].dispatch('submit');
    await settle();
    return event;
}
async function expireRequest(key) {
    const index = env.timeouts.findIndex((t) => t.ms === REQUEST_TIMEOUTS_MS[key]);
    assert.notEqual(index, -1, `há uma requisição pendente com limite de ${REQUEST_TIMEOUTS_MS[key]} ms`);
    env.timeouts.splice(index, 1)[0].fn();
    await settle();
}

// ---------------------------------------------------------------- login

test('antes de o JavaScript inicializar: campos e botão desabilitados, sem ouvinte, nada é enviado', async () => {
    await loadPage({ session: false, initialize: false });

    assert.deepEqual(loginControlsDisabled(), [true, true, true]);
    assert.equal(dom.fixed['#login-form'].listenerCount('submit'), 0);
    assert.equal(await userSubmits('enter'), null, 'Enter não envia: o botão de envio está desabilitado');
    assert.equal(await userSubmits('click'), null);
    assert.equal(env.requests.length, 0);
});

test('inicialização: o formulário só é habilitado DEPOIS de o ouvinte de login estar registrado', async () => {
    await loadPage({ session: false, initialize: false });
    const form = dom.fixed['#login-form'];
    const order = [];
    const register = form.addEventListener.bind(form);
    form.addEventListener = (...args) => { order.push(`ouvinte(desabilitados=${loginControlsDisabled().every(Boolean)})`); register(...args); };

    dom.ready();
    await settle();

    assert.deepEqual(order, ['ouvinte(desabilitados=true)']);
    assert.deepEqual(loginControlsDisabled(), [false, false, false]);
    assert.equal(form.listenerCount('submit'), 1);
});

test('JavaScript inicializado: Enter e clique no botão fazem login normalmente, um POST cada', async () => {
    for (const how of ['enter', 'click']) {
        await loadPage({ session: false });
        dom.fixed['#login-email'].value = 'dona@exemplo.test';
        dom.fixed['#login-password'].value = 'senha-ficticia';

        const event = await userSubmits(how);

        assert.equal(event.defaultPrevented, true, how);
        assert.equal(logins(), 1, how);
        assert.equal(visible('#panel'), true, how);
        assert.ok(env.requests.every((r) => !/senha-ficticia/.test(r.url)), 'nenhuma senha em URL');
    }
});

test('duplo clique no botão de login: uma requisição (o segundo clique encontra o botão desabilitado)', async () => {
    await loadPage({ session: false });
    env.routes[LOGIN] = hang;
    dom.fixed['#login-password'].value = 'senha-ficticia';

    assert.notEqual(await userSubmits('click'), null);
    assert.equal(await userSubmits('click'), null);
    assert.equal(await userSubmits('enter'), null);
    assert.equal(logins(), 1);

    env.timeouts.shift().fn(); // o login pendente expira: o botão volta e um novo envio é possível
    await settle();
    assert.equal(dom.fixed['#login-submit'].disabled, false);
    assert.notEqual(await userSubmits('click'), null);
    assert.equal(logins(), 2);
    env.timeouts.shift().fn();
    await settle();
});

test('logout e nova autenticação: a página recarregada volta desabilitada, é habilitada de novo e faz um único login', async () => {
    await loadPage();
    dom.fixed['#logout-button'].click();
    assert.equal(env.reloads, 1);

    await loadPage({ session: false }); // a página depois do reload
    assert.deepEqual(loginControlsDisabled(), [false, false, false]);
    await submitLogin();
    assert.equal(logins(), 1);
    assert.equal(visible('#panel'), true);
    assert.equal(dom.fixed['#login-form'].listenerCount('submit'), 1);
});

test('login inicial: um POST, sessão salva, painel aberto e uma única consulta de usuários', async () => {
    await loadPage({ session: false });
    assert.equal(visible('#login-gate'), true);
    assert.equal(visible('#panel'), false);
    assert.equal(env.requests.length, 0, 'sem sessão, nada é consultado');

    const event = await submitLogin();

    assert.equal(event.defaultPrevented, true);
    assert.equal(logins(), 1);
    assert.equal(env.requests[0].body, JSON.stringify({ email: 'dona@exemplo.test', password: 'senha-ficticia' }));
    assert.equal(JSON.parse(storage.get(SESSION_KEY)).token, 'jwt-novo');
    assert.equal(visible('#login-gate'), false);
    assert.equal(visible('#panel'), true);
    assert.equal(lists(), 1);
    assert.equal(env.requests[1].headers.Authorization, 'Bearer jwt-novo');
    assert.deepEqual(names(), ['Ana Fictícia', 'Bruno Fictício']);
    assert.equal(env.timeouts.length, 0);
});

test('sessão salva: abre direto no painel, sem login, com uma consulta', async () => {
    await loadPage();
    assert.equal(visible('#panel'), true);
    assert.equal(logins(), 0);
    assert.equal(lists(), 1);
});

test('credenciais inválidas: mensagem, nenhuma sessão, botão liberado; falhas repetidas não acumulam envios', async () => {
    await loadPage({ session: false });
    env.routes[LOGIN] = () => json(401, { message: 'Credenciais inválidas' });

    for (let attempt = 1; attempt <= 3; attempt += 1) {
        await submitLogin();
        assert.equal(logins(), attempt, 'um POST por envio');
        assert.equal(text('#login-error'), 'E-mail ou senha inválidos, ou conta ainda não aprovada.');
        assert.equal(visible('#login-error'), true);
        assert.equal(dom.fixed['#login-submit'].disabled, false);
        assert.equal(text('#login-submit'), 'Entrar');
    }
    assert.equal(storage.get(SESSION_KEY), undefined);
    assert.equal(visible('#panel'), false);

    env.routes[LOGIN] = () => json(200, { token: 'jwt-novo', type: 'Bearer', expiresIn: 3600 });
    await submitLogin();
    assert.equal(logins(), 4);
    assert.equal(lists(), 1);
    assert.equal(visible('#panel'), true);
});

test('dupla submissão: enquanto o login está pendente, um segundo envio não gera outra requisição', async () => {
    await loadPage({ session: false });
    let release;
    env.routes[LOGIN] = () => new Promise((resolve) => { release = () => resolve(json(200, { token: 'jwt-novo', type: 'Bearer', expiresIn: 3600 })); });

    await submitLogin();
    assert.equal(dom.fixed['#login-submit'].disabled, true);
    assert.equal(text('#login-submit'), 'Entrando...');
    const second = await submitLogin(); // Enter de novo
    assert.equal(second.defaultPrevented, true, 'o envio nativo também é bloqueado');
    assert.equal(logins(), 1);

    release();
    await settle();
    assert.equal(visible('#panel'), true);
    assert.equal(lists(), 1);
    assert.equal(dom.fixed['#login-submit'].disabled, false);
});

test('login sem resposta do servidor: mensagem compreensível, botão liberado, nenhuma repetição', async () => {
    await loadPage({ session: false });
    env.routes[LOGIN] = hang;
    await submitLogin();
    env.timeouts.shift().fn();
    await settle();

    assert.match(text('#login-error'), /Não foi possível contatar o servidor/);
    assert.equal(dom.fixed['#login-submit'].disabled, false);
    assert.equal(logins(), 1);
    assert.equal(env.timeouts.length, 0);
});

// ---------------------------------------------------------------- volta ao login

test('sessão expirada (401): volta ao login com aviso; entrar de novo envia UM login e UMA consulta, mesmo após vários ciclos', async () => {
    await loadPage();
    for (let cycle = 1; cycle <= 3; cycle += 1) {
        env.routes[USERS] = () => json(401, { message: 'Não autenticado' });
        dom.tabs[1].click();
        await settle();
        assert.equal(visible('#login-gate'), true, `ciclo ${cycle}`);
        assert.equal(visible('#panel'), false);
        assert.equal(text('#login-error'), 'Sua sessão expirou. Faça login novamente.');
        assert.equal(storage.get(SESSION_KEY), undefined);

        env.routes[USERS] = () => json(200, server);
        const loginsBefore = logins();
        const listsBefore = lists();
        await submitLogin();
        assert.equal(logins(), loginsBefore + 1, `ciclo ${cycle}: um único login`);
        assert.equal(lists(), listsBefore + 1, `ciclo ${cycle}: uma única consulta`);
        assert.equal(visible('#panel'), true);
        assert.equal(visible('#login-error'), false, 'o aviso antigo some ao entrar');
    }
    assert.equal(dom.fixed['#login-form'].listenerCount('submit'), 1, 'um único ouvinte no formulário');
    assert.deepEqual(loginControlsDisabled(), [false, false, false], 'o formulário continua utilizável');
    assert.equal(dom.fixed['#logout-button'].listenerCount('click'), 1);
    for (const tab of dom.tabs) assert.equal(tab.listenerCount('click'), 1);
});

test('403 (conta sem papel OWNER): volta ao login com o motivo, sem sessão; o controle de acesso continua no backend', async () => {
    await loadPage({ session: false });
    env.routes[USERS] = () => json(403, { message: 'Acesso negado' });

    await submitLogin('cozinha@exemplo.test');

    assert.equal(visible('#login-gate'), true);
    assert.equal(visible('#panel'), false);
    assert.match(text('#login-error'), /não possui permissão de administrador/);
    assert.equal(storage.get(SESSION_KEY), undefined);
    assert.deepEqual(names(), [], 'nenhum usuário exibido');

    await submitLogin('cozinha@exemplo.test');
    assert.equal(logins(), 2, 'um POST por envio');
    assert.equal(lists(), 2);
});

test('depois de voltar ao login e entrar de novo, cada aba de filtro dispara uma única consulta', async () => {
    await loadPage();
    env.routes[USERS] = () => json(401, null);
    dom.tabs[1].click();
    await settle();
    env.routes[USERS] = () => json(200, server);
    await submitLogin();
    const before = lists();

    dom.tabs[2].click();
    await settle();

    assert.equal(lists(), before + 1);
    assert.match(env.requests.at(-1).url, /status=APPROVED$/);
    assert.equal(dom.tabs[2].classList.contains('filter-tab--active'), true);
    assert.equal(dom.tabs[0].classList.contains('filter-tab--active'), false);
});

test('logout: limpa a sessão e recarrega uma vez', async () => {
    await loadPage();
    dom.fixed['#logout-button'].click();
    assert.equal(storage.get(SESSION_KEY), undefined);
    assert.equal(env.reloads, 1);
});

// ---------------------------------------------------------------- consulta de usuários

test('lista vazia: mostra "Nenhum usuário encontrado"', async () => {
    await loadPage();
    server = [];
    dom.tabs[3].click();
    await settle();
    assert.equal(visible('#empty-message'), true);
    assert.deepEqual(names(), []);
});

test('consulta sem resposta: expira, avisa com texto claro, mantém a lista e a sessão, não repete sozinha', async () => {
    await loadPage();
    env.routes[USERS] = hang;
    const before = lists();
    dom.tabs[1].click();
    await settle();
    assert.equal(visible('#panel-error'), false, 'ainda aguardando');

    await expireRequest('listUsers');

    assert.equal(visible('#panel-error'), true);
    assert.match(text('#panel-error'), /demorou para responder/);
    assert.match(text('#panel-error'), /Não foi possível carregar os usuários/);
    assert.deepEqual(names(), ['Ana Fictícia', 'Bruno Fictício'], 'usuários já exibidos preservados');
    assert.equal(lists(), before + 1);
    assert.equal(env.timeouts.length, 0);
    assert.notEqual(storage.get(SESSION_KEY), undefined, 'tempo esgotado não é sessão expirada');
    assert.equal(visible('#panel'), true);

    env.routes[USERS] = () => json(200, server);
    dom.tabs[0].click();
    await settle();
    assert.equal(visible('#panel-error'), false, 'a tentativa seguinte, pelo filtro, limpa o aviso');
});

test('erro de rede e erro 5xx na consulta: mensagens próprias, sem o texto do navegador nem do servidor', async () => {
    await loadPage();
    env.routes[USERS] = networkDown;
    dom.tabs[1].click();
    await settle();
    assert.equal(text('#panel-error'), 'Não foi possível conectar ao servidor. Verifique sua conexão.');
    assert.deepEqual(names(), ['Ana Fictícia', 'Bruno Fictício']);

    env.routes[USERS] = () => json(503, { message: 'detalhe interno do servidor' });
    dom.tabs[2].click();
    await settle();
    assert.equal(text('#panel-error'), 'Erro temporário do servidor. Tente novamente em instantes.');
    assert.equal(env.timeouts.length, 0);
});

test('respostas fora de ordem: só a consulta mais recente desenha a lista', async () => {
    await loadPage();
    let releaseOld;
    env.routes[USERS] = (request) => (/status=PENDING/.test(request.url)
        ? new Promise((resolve) => { releaseOld = () => resolve(json(200, [makeUser({ name: 'Resposta Antiga' })])); })
        : json(200, [makeUser({ name: 'Resposta Nova', status: 'APPROVED' })]));

    dom.tabs[1].click(); // Pendentes (lenta)
    dom.tabs[2].click(); // Aprovados (rápida)
    await settle();
    assert.deepEqual(names(), ['Resposta Nova']);

    releaseOld();
    await settle();
    assert.deepEqual(names(), ['Resposta Nova']);
});

// ---------------------------------------------------------------- aprovar e rejeitar

test('aprovação bem-sucedida: um PATCH, lista recarregada, sem aviso', async () => {
    await loadPage();
    env.routes[APPROVE] = () => { server = [{ ...server[0], status: 'APPROVED' }, server[1]]; return json(200, server[0]); };
    const before = lists();

    button('approve').click();
    await settle();

    assert.equal(writes(), 1);
    assert.match(env.requests.find((r) => r.method === 'PATCH').url, /\/admin\/users\/u-1\/approve$/);
    assert.equal(lists(), before + 1);
    assert.equal(badge(0), 'Aprovado');
    assert.equal(button('approve'), undefined, 'usuário aprovado não tem mais ações');
    assert.equal(visible('#panel-error'), false);
});

test('aprovação sem resposta, mas APLICADA: não repete, não afirma falha, recarrega e o aviso continua visível', async () => {
    await loadPage();
    env.routes[APPROVE] = (request) => { server = [{ ...server[0], status: 'APPROVED' }, server[1]]; return hang(request); };
    const before = lists();

    const clicked = button('approve');
    clicked.click();
    await settle();
    assert.equal(clicked.disabled, true);
    assert.equal(clicked.textContent, 'Aprovando...');
    clicked.click(); // duplo clique: botão desabilitado
    await settle();
    assert.equal(writes(), 1);

    await expireRequest('userAction');

    assert.equal(writes(), 1, 'nenhum PATCH automático');
    assert.equal(lists(), before + 1, 'uma reconsulta');
    assert.equal(visible('#panel-error'), true);
    assert.match(text('#panel-error'), /Não foi possível confirmar se o cadastro foi aprovado/);
    assert.match(text('#panel-error'), /confira antes de repetir/);
    assert.doesNotMatch(text('#panel-error'), /Tente novamente/);
    assert.equal(badge(0), 'Aprovado', 'a lista mostra o que o backend gravou');
    assert.equal(env.timeouts.length, 0);
    assert.notEqual(storage.get(SESSION_KEY), undefined);
});

test('aprovação com erro 500 NÃO aplicada: aviso de resultado não confirmado; só um novo clique envia outro PATCH', async () => {
    await loadPage();
    env.routes[APPROVE] = () => json(500, { message: 'detalhe interno do servidor' });

    button('approve').click();
    await settle();

    assert.match(text('#panel-error'), /Não foi possível confirmar se o cadastro foi aprovado/);
    assert.doesNotMatch(text('#panel-error'), /detalhe interno/);
    assert.equal(writes(), 1);
    assert.equal(badge(0), 'Pendente');
    assert.equal(button('approve').disabled, false);

    env.routes[APPROVE] = () => { server = [{ ...server[0], status: 'APPROVED' }, server[1]]; return json(200, server[0]); };
    button('approve').click();
    await settle();
    assert.equal(writes(), 2);
    assert.equal(badge(0), 'Aprovado');
    assert.equal(visible('#panel-error'), false);
});

test('aprovação inconclusiva e a reconsulta também falha: mantém a incerteza, pede para recarregar e libera o botão', async () => {
    await loadPage();
    env.routes[APPROVE] = networkDown;
    env.routes[USERS] = networkDown;
    const clicked = button('approve');

    clicked.click();
    await settle();

    assert.equal(visible('#panel-error'), true);
    assert.match(text('#panel-error'), /Não foi possível confirmar se o cadastro foi aprovado/);
    assert.match(text('#panel-error'), /Recarregue a página/);
    assert.doesNotMatch(text('#panel-error'), /Failed to fetch/);
    assert.equal(writes(), 1);
    assert.equal(clicked.disabled, false, 'o botão não fica preso em "Aprovando..."');
    assert.equal(clicked.textContent, 'Aprovar');
    assert.deepEqual(names(), ['Ana Fictícia', 'Bruno Fictício']);
});

test('rejeição: pede confirmação; cancelada, nada é enviado', async () => {
    await loadPage();
    env.confirmAnswers = [false];
    button('reject').click();
    await settle();
    assert.equal(env.confirms.length, 1);
    assert.equal(writes(), 0);
});

test('rejeição com 409 ou 404: o motivo fica VISÍVEL depois de a lista ser recarregada, sem repetição', async () => {
    for (const [status, expected] of [[409, /já foi processado/], [404, /não existe mais/]]) {
        await loadPage();
        env.confirmAnswers = [true];
        env.routes[REJECT] = () => { server = [{ ...server[0], status: 'APPROVED' }, server[1]]; return json(status, { message: 'conflito' }); };
        const before = lists();

        button('reject').click();
        await settle();

        assert.equal(writes(), 1, String(status));
        assert.match(env.requests.find((r) => r.method === 'PATCH').url, /\/admin\/users\/u-1\/reject$/);
        assert.equal(lists(), before + 1);
        assert.equal(visible('#panel-error'), true, `${status}: aviso visível`);
        assert.match(text('#panel-error'), expected);
        assert.equal(badge(0), 'Aprovado');
    }
});

test('rejeição sem resposta: resultado não confirmado, um único PATCH', async () => {
    await loadPage();
    env.confirmAnswers = [true];
    env.routes[REJECT] = hang;

    button('reject').click();
    await settle();
    await expireRequest('userAction');

    assert.match(text('#panel-error'), /Não foi possível confirmar se o cadastro foi rejeitado/);
    assert.equal(writes(), 1);
});

test('401 ou 403 numa ação: volta ao login, sem recarregar a lista com o token recusado', async () => {
    for (const [status, expected] of [[401, /sessão expirou/], [403, /não possui permissão/]]) {
        await loadPage();
        env.routes[APPROVE] = () => json(status, null);
        const before = lists();

        button('approve').click();
        await settle();

        assert.equal(visible('#login-gate'), true);
        assert.match(text('#login-error'), expected);
        assert.equal(storage.get(SESSION_KEY), undefined);
        assert.equal(lists(), before);
        assert.equal(writes(), 1);
    }
});

test('resposta atrasada de uma sessão encerrada não derruba a sessão nova nem mexe na tela', async () => {
    await loadPage();
    let releaseOld;
    env.routes[APPROVE] = () => new Promise((resolve) => { releaseOld = () => resolve(json(401, null)); });
    button('approve').click();
    await settle();

    env.routes[USERS] = () => json(401, null);
    dom.tabs[1].click();
    await settle();
    assert.equal(visible('#login-gate'), true);

    env.routes[USERS] = () => json(200, server);
    await submitLogin();
    assert.equal(visible('#panel'), true);
    const requestsBefore = env.requests.length;

    releaseOld();
    await settle();

    assert.equal(visible('#panel'), true, 'a sessão nova continua aberta');
    assert.equal(JSON.parse(storage.get(SESSION_KEY)).token, 'jwt-novo');
    assert.equal(visible('#panel-error'), false);
    assert.equal(env.requests.length, requestsBefore);
});

test('sessão recusada (401 ou 403): a lista de funcionários sai da tela junto com o painel', async () => {
    for (const status of [401, 403]) {
        await loadPage();
        assert.ok(cards().length > 0, 'a lista estava carregada');
        env.routes[APPROVE] = () => json(status, null);

        button('approve').click();
        await settle();

        assert.equal(visible('#login-gate'), true);
        assert.equal(cards().length, 0, 'nomes e e-mails não ficam no DOM depois que a sessão acaba');
    }
});
