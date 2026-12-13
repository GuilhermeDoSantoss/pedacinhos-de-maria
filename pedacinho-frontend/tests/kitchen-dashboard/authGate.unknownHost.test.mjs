/**
 * K4 — Kitchen aberto num endereço desconhecido (regra do K2): os módulos não carregam, e os formulários de
 * login e cadastro continuam como o index.html os entrega — desabilitados e sem ouvintes. Nada é enviado.
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import { installFakeDom, FakeElement } from './fakeDom.mjs';

const calls = [];
globalThis.window = { location: { hostname: 'preview-123.onrender.com' } };
globalThis.localStorage = { getItem: () => null, setItem() {}, removeItem() {} };
globalThis.fetch = async (url) => { calls.push(`fetch ${url}`); throw new Error('não deveria ser chamado'); };
globalThis.WebSocket = class { constructor(url) { calls.push(`ws ${url}`); } };
const dom = installFakeDom();
const CONTROLS = ['#login-email', '#login-password', '#login-submit', '#register-name', '#register-email', '#register-password', '#register-submit'];
for (const selector of [...CONTROLS, '#login-form', '#register-form']) dom.fixed[selector] = new FakeElement('input');
for (const selector of CONTROLS) dom.fixed[selector].disabled = true;
const notices = [];
document.body = { prepend: (node) => notices.push(node) };
document.createElement = () => ({ style: {}, textContent: '', setAttribute() {} });

test('18. endereço desconhecido: login e cadastro permanecem desabilitados, sem ouvintes, e nada é enviado', async () => {
    for (const module of ['dashboard.js', 'auth/authGate.js', 'auth/authApi.js']) {
        await assert.rejects(import(`../../kitchen-dashboard/js/${module}`), /Ambiente não reconhecido/, module);
    }
    assert.equal(dom.documentHandlers.DOMContentLoaded, undefined, 'o painel nem chega a registrar a inicialização');
    for (const selector of CONTROLS) assert.equal(dom.fixed[selector].disabled, true, selector);
    for (const form of ['#login-form', '#register-form']) assert.equal((dom.fixed[form].handlers.submit ?? []).length, 0);
    assert.match(notices[0].textContent, /não está configurado/);
    assert.deepEqual(calls, []);
});
