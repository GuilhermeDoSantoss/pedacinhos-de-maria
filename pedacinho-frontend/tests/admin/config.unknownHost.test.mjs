/**
 * A1 — Admin aberto num endereço desconhecido: o painel não carrega e nada é enviado a lugar nenhum — nem
 * requisição, nem o JWT guardado — e o formulário de login fica inerte (sem JavaScript, enviá-lo colocaria
 * e-mail e senha na URL). Módulos reais; rede falsa.
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { installFakeDom } from './fakeDom.mjs';

const calls = [];
globalThis.window = { location: { hostname: 'preview-123.onrender.com' } };
globalThis.localStorage = { getItem: () => JSON.stringify({ token: 'jwt-ficticio', expiresAt: Date.now() + 3_600_000 }), setItem() {}, removeItem() {} };
globalThis.fetch = async (url) => { calls.push(`fetch ${url}`); throw new Error('não deveria ser chamado'); };
const dom = installFakeDom();
const controls = ['#login-email', '#login-password', '#login-submit'].map((selector) => dom.fixed[selector]);
document.querySelectorAll = (selector) => (selector === 'form' ? [dom.fixed['#login-form']] : (selector === 'input, button' ? controls : []));

test('endereço desconhecido: nenhum módulo que fala com o backend carrega, a tela explica e o login fica inerte', async () => {
    for (const module of ['app.js', 'usersApi.js', 'authApi.js', 'usersView.js', 'adminGate.js']) {
        await assert.rejects(import(`../../admin/js/${module}`), /Ambiente não reconhecido/, module);
    }
    assert.deepEqual(calls, [], 'nenhuma requisição');
    assert.equal(dom.body.children.length, 1, 'um único aviso');
    assert.match(dom.body.children[0].textContent, /não está configurado/);
    assert.equal(dom.body.children[0].attributes.role, 'alert');

    for (const control of controls) assert.equal(control.disabled, true);
    const event = dom.fixed['#login-form'].dispatch('submit');
    assert.equal(event.defaultPrevented, true, 'o envio nativo do formulário é bloqueado');
    assert.deepEqual(calls, []);
});

test('index.html: sem JavaScript o login é inerte — campos e botão desabilitados, envio nativo bloqueado, aviso em <noscript>', async () => {
    const html = await readFile(new URL('../../admin/index.html', import.meta.url), 'utf-8');
    const form = html.match(/<form id="login-form"[^>]*>/)[0];
    assert.match(form, /method="post"/, 'mesmo que algo force o envio, nada vai para a URL');
    assert.match(form, /onsubmit="return false"/);
    assert.doesNotMatch(form, /action=/);
    for (const id of ['login-email', 'login-password', 'login-submit']) {
        const tag = html.match(new RegExp(`<(input|button)[^>]*id="${id}"[^>]*>`))[0];
        assert.match(tag, /\sdisabled(\s|>)/, `${id} chega desabilitado`);
    }
    const formHtml = html.slice(html.indexOf('<form id="login-form"'), html.indexOf('</form>'));
    assert.equal((formHtml.match(/<(input|button|select|textarea)\b/g) ?? []).length, 3, 'nenhum outro controle no formulário');
    assert.match(html, /<noscript>[\s\S]*JavaScript[\s\S]*<\/noscript>/);
});
