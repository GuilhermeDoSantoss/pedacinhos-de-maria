/**
 * K4 — formulários de login e cadastro da cozinha: dashboard.js, authGate.js, authApi.js e session.js REAIS.
 * Só o navegador é falso (DOM mínimo, fetch, localStorage, timers). Cada cenário é uma página nova, com os
 * controles no estado em que o index.html os entrega (desabilitados). Dados fictícios.
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { installFakeDom, FakeElement } from './fakeDom.mjs';

const storage = new Map();
const env = { requests: [], routes: {}, timeouts: [], reloads: 0, alerts: [] };
let dom;
let scenario = 0;
let timerId = 0;

globalThis.window = { location: { hostname: 'localhost', reload: () => { env.reloads += 1; } }, confirm: () => false };
globalThis.alert = (message) => env.alerts.push(message);
globalThis.WebSocket = class { constructor() { throw new Error('não deveria conectar neste teste'); } };
globalThis.localStorage = { getItem: (k) => storage.get(k) ?? null, setItem: (k, v) => storage.set(k, v), removeItem: (k) => storage.delete(k) };
globalThis.setTimeout = (fn, ms) => { const id = ++timerId; env.timeouts.push({ id, fn, ms }); return id; };
globalThis.clearTimeout = (id) => { const i = env.timeouts.findIndex((t) => t.id === id); if (i >= 0) env.timeouts.splice(i, 1); };

const json = (status, body) => ({ ok: status >= 200 && status < 300, status, json: async () => body });
const hang = (request) => new Promise((resolve, reject) => {
    request.signal?.addEventListener('abort', () => reject(new DOMException('The operation was aborted.', 'AbortError')));
});
globalThis.fetch = async (url, options = {}) => {
    const request = { url: String(url), method: options.method ?? 'GET', headers: options.headers ?? {}, body: options.body, signal: options.signal };
    env.requests.push(request);
    for (const [pattern, handler] of Object.entries(env.routes)) {
        if (`${request.method} ${request.url}`.match(new RegExp(pattern))) return handler(request);
    }
    throw new Error(`rota não prevista no teste: ${request.method} ${request.url}`);
};

const { saveSession } = await import('../../kitchen-dashboard/js/auth/session.js');

const SESSION_KEY = 'pedacinho_kitchen_session';
const LOGIN = 'POST .*/auth/login$';
const REGISTER = 'POST .*/auth/register$';
const LOGIN_CONTROLS = ['#login-email', '#login-password', '#login-submit'];
const REGISTER_CONTROLS = ['#register-name', '#register-email', '#register-password', '#register-submit'];
const AUTH_ELEMENTS = {
    '#login-form': 'form', '#register-form': 'form', '#login-email': 'input', '#login-password': 'input', '#login-submit': 'button',
    '#login-error': 'p', '#register-name': 'input', '#register-email': 'input', '#register-password': 'input', '#register-submit': 'button',
    '#register-error': 'p', '#pending-message': 'div', '#show-register-button': 'button', '#show-login-button': 'button',
    '#back-to-login-button': 'button',
};
const flush = () => new Promise((resolve) => setImmediate(resolve));
const settle = async () => { for (let i = 0; i < 6; i += 1) await flush(); };
const count = (pattern) => env.requests.filter((r) => pattern.test(r.url)).length;
const logins = () => count(/auth\/login$/);
const registers = () => count(/auth\/register$/);
const visible = (selector) => !dom.fixed[selector].classList.contains('hidden');
const text = (selector) => dom.fixed[selector].textContent;
const disabled = (selectors) => selectors.map((selector) => dom.fixed[selector].disabled);
const listeners = (selector, type) => (dom.fixed[selector].handlers[type] ?? []).length;

/** Página nova no estado do index.html: tela de login visível, cadastro oculto, TODOS os controles desabilitados. */
async function loadPage({ session = false, initialize = true, without = [] } = {}) {
    dom = installFakeDom();
    for (const [selector, tag] of Object.entries(AUTH_ELEMENTS)) dom.fixed[selector] = new FakeElement(tag);
    for (const selector of ['#register-form', '#login-error', '#register-error', '#pending-message', '#show-login-button', '#shift-gate']) dom.fixed[selector].classList.add('hidden');
    for (const selector of [...LOGIN_CONTROLS, ...REGISTER_CONTROLS]) { dom.fixed[selector].disabled = true; dom.fixed[selector].value = ''; }
    dom.fixed['#register-form'].reset = () => { for (const selector of REGISTER_CONTROLS.slice(0, 3)) dom.fixed[selector].value = ''; };
    for (const selector of without) delete dom.fixed[selector];
    env.requests.length = 0; env.timeouts.length = 0; env.reloads = 0; env.alerts.length = 0;
    storage.clear();
    if (session) saveSession('jwt-ficticio', 3600);
    env.routes = {
        [LOGIN]: () => json(200, { token: 'jwt-novo', type: 'Bearer', expiresIn: 3600 }),
        [REGISTER]: () => json(201, { id: 'u-9', name: 'Nova Pessoa Fictícia', email: 'nova@exemplo.test', role: 'KITCHEN', status: 'PENDING' }),
    };
    scenario += 1;
    await import(`../../kitchen-dashboard/js/dashboard.js?k4=${scenario}`);
    let failure = null;
    if (initialize) { try { dom.documentHandlers.DOMContentLoaded(); } catch (err) { failure = err; } }
    await settle();
    return failure;
}

/**
 * Enter num campo ou clique no botão de envio, como o navegador faz: o formulário só é enviado se o botão de
 * envio estiver habilitado. Devolve o evento, ou null quando o navegador não envia nada.
 */
async function userSubmits(form, how = 'enter') {
    const submit = dom.fixed[form === '#login-form' ? '#login-submit' : '#register-submit'];
    if (submit.disabled) return null;
    const event = { type: 'submit', how, defaultPrevented: false, preventDefault() { this.defaultPrevented = true; } };
    for (const handler of dom.fixed[form].handlers.submit ?? []) handler(event);
    await settle();
    return event;
}
function fillLogin(email = 'cozinha@exemplo.test', password = 'senha-ficticia-1') {
    dom.fixed['#login-email'].value = email;
    dom.fixed['#login-password'].value = password;
}
function fillRegister(name = 'Nova Pessoa Fictícia', email = 'nova@exemplo.test', password = 'senha-ficticia-2') {
    dom.fixed['#register-name'].value = name;
    dom.fixed['#register-email'].value = email;
    dom.fixed['#register-password'].value = password;
}
const noCredentialInUrl = () => env.requests.every((r) => !/senha|password|exemplo\.test/.test(r.url));

// ------------------------------------------------------------ sem JavaScript / antes da inicialização

test('1, 2 e 6. index.html: sem JavaScript, login e cadastro são inertes — controles desabilitados, envio nativo bloqueado, aviso em <noscript>', async () => {
    const html = await readFile(new URL('../../kitchen-dashboard/index.html', import.meta.url), 'utf-8');
    for (const [id, controls] of [['login-form', 3], ['register-form', 4]]) {
        const start = html.indexOf(`<form id="${id}"`);
        const formHtml = html.slice(start, html.indexOf('</form>', start));
        const open = formHtml.match(/^<form[^>]*>/)[0];
        assert.match(open, /method="post"/, `${id}: mesmo um envio forçado não coloca nada na URL`);
        assert.match(open, /onsubmit="return false"/, id);
        assert.doesNotMatch(open, /action=/, id);
        const tags = formHtml.match(/<(input|button|select|textarea)\b[^>]*>/g) ?? [];
        assert.equal(tags.length, controls, `${id}: quantidade de controles`);
        for (const tag of tags) assert.match(tag, /\sdisabled(\s|>)/, `${id}: ${tag} chega desabilitado`);
    }
    assert.match(html, /<noscript>[\s\S]*JavaScript[\s\S]*<\/noscript>/);
});

test('3 e 4. antes de o módulo inicializar: login e cadastro desabilitados, sem ouvintes, nada é enviado', async () => {
    await loadPage({ initialize: false });

    assert.deepEqual(disabled(LOGIN_CONTROLS), [true, true, true]);
    assert.deepEqual(disabled(REGISTER_CONTROLS), [true, true, true, true]);
    assert.equal(listeners('#login-form', 'submit'), 0);
    assert.equal(listeners('#register-form', 'submit'), 0);
    for (const form of ['#login-form', '#register-form']) {
        assert.equal(await userSubmits(form, 'enter'), null);
        assert.equal(await userSubmits(form, 'click'), null);
    }
    assert.equal(env.requests.length, 0);
});

test('5. falha durante a inicialização: nenhum formulário fica habilitado nem com ouvinte pela metade', async () => {
    for (const missing of ['#back-to-login-button', '#register-submit', '#login-password', '#register-form']) {
        const failure = await loadPage({ without: [missing] });

        assert.ok(failure instanceof Error, `${missing}: a inicialização falha de forma explícita`);
        for (const selector of [...LOGIN_CONTROLS, ...REGISTER_CONTROLS]) {
            if (dom.fixed[selector]) assert.equal(dom.fixed[selector].disabled, true, `${missing}: ${selector} continua desabilitado`);
        }
        for (const form of ['#login-form', '#register-form']) {
            if (dom.fixed[form]) assert.equal(listeners(form, 'submit'), 0, `${missing}: ${form} sem ouvinte`);
        }
        assert.equal(env.requests.length, 0);
    }
});

test('7. inicialização: os controles só são habilitados DEPOIS de os dois ouvintes de envio estarem registrados', async () => {
    await loadPage({ initialize: false });
    const order = [];
    for (const form of ['#login-form', '#register-form']) {
        const element = dom.fixed[form];
        const register = element.addEventListener.bind(element);
        element.addEventListener = (...args) => {
            order.push(`${form} desabilitados=${disabled([...LOGIN_CONTROLS, ...REGISTER_CONTROLS]).every(Boolean)}`);
            register(...args);
        };
    }

    dom.documentHandlers.DOMContentLoaded();

    assert.deepEqual(order, ['#login-form desabilitados=true', '#register-form desabilitados=true']);
    assert.deepEqual(disabled(LOGIN_CONTROLS), [false, false, false]);
    assert.deepEqual(disabled(REGISTER_CONTROLS), [false, false, false, false]);
    assert.equal(listeners('#login-form', 'submit'), 1);
    assert.equal(listeners('#register-form', 'submit'), 1);
});

test('sessão já válida: a tela de login nem é inicializada e os formulários ocultos continuam desabilitados', async () => {
    await loadPage({ session: true });
    assert.equal(visible('#auth-gate'), false);
    assert.equal(visible('#shift-gate'), true);
    assert.deepEqual(disabled([...LOGIN_CONTROLS, ...REGISTER_CONTROLS]), [true, true, true, true, true, true, true]);
    assert.equal(env.requests.length, 0);
});

// ------------------------------------------------------------ login

test('8, 9, 19 e 21. login por Enter e por clique: um POST com o contrato atual, sessão salva, início de turno liberado, nada na URL', async () => {
    for (const how of ['enter', 'click']) {
        await loadPage();
        fillLogin(' cozinha@exemplo.test ');

        const event = await userSubmits('#login-form', how);

        assert.equal(event.defaultPrevented, true, how);
        assert.equal(logins(), 1, how);
        assert.equal(env.requests[0].url, 'http://localhost:8080/api/v1/auth/login');
        assert.equal(env.requests[0].body, JSON.stringify({ email: 'cozinha@exemplo.test', password: 'senha-ficticia-1' }));
        assert.equal(env.requests[0].headers.Authorization, undefined);
        const session = JSON.parse(storage.get(SESSION_KEY));
        assert.equal(session.token, 'jwt-novo');
        assert.ok(session.expiresAt > Date.now() + 3_500_000 && session.expiresAt <= Date.now() + 3_600_000, 'expiração inalterada (1 h)');
        assert.equal(visible('#auth-gate'), false);
        assert.equal(visible('#shift-gate'), true);
        assert.ok(noCredentialInUrl());
        assert.equal(env.requests.length, 1, 'nenhuma outra requisição antes de iniciar o turno');
        assert.equal(env.timeouts.length, 0);
    }
});

test('12. dupla submissão de login: uma requisição enquanto a primeira está pendente; depois, um novo envio funciona', async () => {
    await loadPage();
    env.routes[LOGIN] = hang;
    fillLogin();

    assert.notEqual(await userSubmits('#login-form', 'click'), null);
    assert.equal(dom.fixed['#login-submit'].disabled, true);
    assert.equal(text('#login-submit'), 'Entrando...');
    assert.equal(await userSubmits('#login-form', 'click'), null, 'o navegador não envia com o botão desabilitado');
    // envio programático repetido (ex.: extensão do navegador): o módulo também recusa
    const forced = { defaultPrevented: false, preventDefault() { this.defaultPrevented = true; } };
    for (const handler of dom.fixed['#login-form'].handlers.submit) handler(forced);
    await settle();
    assert.equal(forced.defaultPrevented, true);
    assert.equal(logins(), 1);

    env.timeouts.shift().fn();
    await settle();
    assert.match(text('#login-error'), /Não foi possível contatar o servidor/);
    assert.equal(dom.fixed['#login-submit'].disabled, false);
    assert.equal(text('#login-submit'), 'Entrar');
    env.routes[LOGIN] = () => json(200, { token: 'jwt-novo', type: 'Bearer', expiresIn: 3600 });
    await userSubmits('#login-form', 'enter');
    assert.equal(logins(), 2);
    assert.equal(visible('#shift-gate'), true);
});

test('14. credenciais inválidas: mensagem genérica, sem sessão, sem a senha na tela; tentativas repetidas enviam um POST cada', async () => {
    await loadPage();
    env.routes[LOGIN] = () => json(401, { message: 'Credenciais inválidas' });
    fillLogin();

    for (let attempt = 1; attempt <= 3; attempt += 1) {
        await userSubmits('#login-form', 'enter');
        assert.equal(logins(), attempt);
        assert.equal(text('#login-error'), 'E-mail ou senha inválidos, ou sua conta ainda não foi aprovada pela responsável pelo estabelecimento.');
        assert.equal(visible('#login-error'), true);
        assert.doesNotMatch(text('#login-error'), /senha-ficticia/);
    }
    assert.equal(storage.get(SESSION_KEY), undefined);
    assert.equal(visible('#auth-gate'), true);
    assert.equal(visible('#shift-gate'), false);
    assert.equal(dom.fixed['#login-submit'].disabled, false);
});

// ------------------------------------------------------------ cadastro

test('10, 11 e 15. cadastro por Enter e por clique: um POST com o contrato atual, fica PENDENTE de aprovação, sem sessão', async () => {
    for (const how of ['enter', 'click']) {
        await loadPage();
        dom.fixed['#show-register-button'].click();
        assert.equal(visible('#register-form'), true);
        assert.equal(visible('#login-form'), false);
        fillRegister(' Nova Pessoa Fictícia ');

        const event = await userSubmits('#register-form', how);

        assert.equal(event.defaultPrevented, true, how);
        assert.equal(registers(), 1, how);
        assert.equal(env.requests[0].url, 'http://localhost:8080/api/v1/auth/register');
        assert.equal(env.requests[0].body, JSON.stringify({ name: 'Nova Pessoa Fictícia', email: 'nova@exemplo.test', password: 'senha-ficticia-2' }));
        assert.equal(visible('#pending-message'), true, 'aguardando aprovação');
        assert.equal(visible('#register-form'), false);
        assert.equal(dom.fixed['#register-password'].value, '', 'a senha digitada é apagada do formulário');
        assert.equal(storage.get(SESSION_KEY), undefined, 'cadastro não dá acesso');
        assert.equal(visible('#shift-gate'), false);
        assert.equal(logins(), 0);
        assert.ok(noCredentialInUrl());
    }
});

test('13. dupla submissão de cadastro: uma requisição enquanto a primeira está pendente', async () => {
    await loadPage();
    dom.fixed['#show-register-button'].click();
    env.routes[REGISTER] = hang;
    fillRegister();

    assert.notEqual(await userSubmits('#register-form', 'click'), null);
    assert.equal(text('#register-submit'), 'Enviando...');
    assert.equal(await userSubmits('#register-form', 'click'), null);
    const forced = { defaultPrevented: false, preventDefault() { this.defaultPrevented = true; } };
    for (const handler of dom.fixed['#register-form'].handlers.submit) handler(forced);
    await settle();
    assert.equal(forced.defaultPrevented, true);
    assert.equal(registers(), 1);

    env.timeouts.shift().fn();
    await settle();
    assert.equal(dom.fixed['#register-submit'].disabled, false);
    assert.equal(text('#register-submit'), 'Criar acesso');
});

test('validação e erros do cadastro preservados: dados inválidos não saem do navegador; 409 avisa e-mail já cadastrado', async () => {
    await loadPage();
    dom.fixed['#show-register-button'].click();
    for (const [args, expected] of [[['A', 'nova@exemplo.test', 'senha-ficticia-2'], /Nome deve ter/], [['Nova Pessoa', 'sem-arroba', 'senha-ficticia-2'], /E-mail em formato inválido/],
        [['Nova Pessoa', 'nova@exemplo.test', 'curta'], /Senha deve ter entre 8 e 72/]]) {
        fillRegister(...args);
        await userSubmits('#register-form', 'enter');
        assert.match(text('#register-error'), expected);
    }
    assert.equal(registers(), 0);

    env.routes[REGISTER] = () => json(409, { message: 'conflito' });
    fillRegister();
    await userSubmits('#register-form', 'enter');
    assert.equal(text('#register-error'), 'Já existe uma conta cadastrada com este e-mail.');
    assert.equal(registers(), 1);
    assert.equal(visible('#pending-message'), false);
});

test('login pendente não bloqueia o cadastro, e o cadastro não dispara login', async () => {
    await loadPage();
    env.routes[LOGIN] = hang;
    fillLogin();
    await userSubmits('#login-form', 'enter');

    dom.fixed['#show-register-button'].click();
    fillRegister();
    assert.notEqual(await userSubmits('#register-form', 'enter'), null);

    assert.equal(registers(), 1);
    assert.equal(logins(), 1);
    assert.equal(visible('#pending-message'), true);
    env.timeouts.shift().fn(); // encerra o login pendente
    await settle();
});

// ------------------------------------------------------------ navegação e sessão

test('16. ir e voltar entre login e cadastro várias vezes: um ouvinte por elemento, controles sempre utilizáveis, um POST por envio', async () => {
    await loadPage();
    for (let i = 0; i < 3; i += 1) {
        dom.fixed['#show-register-button'].click();
        assert.equal(visible('#register-form'), true);
        dom.fixed['#show-login-button'].click();
        assert.equal(visible('#login-form'), true);
    }
    dom.fixed['#show-register-button'].click();
    fillRegister();
    await userSubmits('#register-form', 'enter');
    dom.fixed['#back-to-login-button'].click();
    assert.equal(visible('#login-form'), true);
    assert.equal(visible('#pending-message'), false);

    fillLogin();
    await userSubmits('#login-form', 'enter');

    assert.equal(registers(), 1);
    assert.equal(logins(), 1);
    assert.equal(listeners('#login-form', 'submit'), 1);
    assert.equal(listeners('#register-form', 'submit'), 1);
    for (const selector of ['#show-register-button', '#show-login-button', '#back-to-login-button']) assert.equal(listeners(selector, 'click'), 1);
});

test('17. logout e nova autenticação: a página recarregada volta desabilitada, é habilitada de novo e faz um único login', async () => {
    await loadPage({ session: true });
    dom.fixed['#logout-button'].click();
    assert.equal(env.reloads, 1);
    assert.equal(storage.get(SESSION_KEY), undefined);

    await loadPage({ initialize: false }); // a página logo depois do reload
    assert.deepEqual(disabled(LOGIN_CONTROLS), [true, true, true]);
    dom.documentHandlers.DOMContentLoaded();
    assert.deepEqual(disabled(LOGIN_CONTROLS), [false, false, false]);
    fillLogin();
    await userSubmits('#login-form', 'enter');
    assert.equal(logins(), 1);
    assert.equal(listeners('#login-form', 'submit'), 1);
    assert.equal(visible('#shift-gate'), true);
});

test('index.html: o formulário de recusa por código também não faz envio nativo (nada vai para a URL)', async () => {
    const html = await readFile(new URL('../../kitchen-dashboard/index.html', import.meta.url), 'utf-8');
    const open = html.slice(html.indexOf('<form id="optout-form"')).match(/^<form[^>]*>/)[0];
    assert.match(open, /method="post"/);
    assert.match(open, /onsubmit="return false"/);
    assert.doesNotMatch(open, /action=/);
});
