/**
 * V1 — movimento do Admin (admin/js/motion.js REAL, navegador mínimo de tests/support/motionEnv.mjs).
 * O módulo só observa a tela: estes testes garantem que ele anima a entrada do painel e dos cartões, destaca o
 * cartão cujo estado mudou, respeita "reduzir movimento" e não toca em autenticação, filtros ou aprovações
 * (A1 continua nos testes próprios, que nem carregam este arquivo).
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { El, makeEnv } from '../support/motionEnv.mjs';

const { initMotion } = await import('../../admin/js/motion.js'); // sem document global: não se inicia sozinho

function open(options = {}) {
    const env = makeEnv(options);
    const gate = new El('div', { attrs: { id: 'login-gate' }, parent: env.body });
    const submit = new El('button', { attrs: { id: 'login-submit' }, classes: ['btn'], parent: gate });
    submit.disabled = true; // como no HTML, até o A1 habilitar
    const panel = new El('div', { attrs: { id: 'panel' }, classes: ['panel', 'hidden'], parent: env.body });
    const error = new El('p', { attrs: { id: 'panel-error' }, classes: ['panel-error', 'hidden'], parent: panel });
    const tab = new El('button', { classes: ['filter-tab'], parent: panel });
    const list = new El('div', { attrs: { id: 'users-list' }, parent: panel });
    const stop = initMotion(env.doc, env.win);
    const observerOf = (el) => env.mos.find((mo) => mo.targets.some((t) => t.target === el));
    const card = (email, status) => {
        const el = new El('article', { classes: ['user-card'] });
        new El('p', { classes: ['user-card__email'], text: email, parent: el });
        new El('span', { classes: ['status-badge', `status-badge--${status}`], parent: el });
        return el;
    };
    /** Como o usersView faz: esvazia a lista e a preenche de novo. */
    const render = (cards) => {
        [...list.children].forEach((c) => c.remove());
        list.append(...cards);
        observerOf(list).notify([]);
    };
    const end = (el, animationName) => env.doc.dispatch('animationend', { target: el, animationName });
    return { env, gate, submit, panel, error, tab, list, stop, observerOf, card, render, end };
}
const extra = (el) => el.classList.list.filter((c) => !['user-card', 'btn', 'filter-tab', 'panel', 'panel-error'].includes(c)).sort();

test('lista carregada: cartões entram em sequência e a classe sai ao fim da animação', () => {
    const page = open();
    const cards = Array.from({ length: 11 }, (_, i) => page.card(`pessoa${i}@exemplo.test`, 'pending'));
    page.render(cards);
    assert.ok(cards.every((c) => extra(c).join() === 'is-entering'));
    assert.deepEqual(cards.slice(0, 3).map((c) => c.props['--enter-index']), ['0', '1', '2']);
    assert.equal(cards[10].props['--enter-index'], '8', 'atraso limitado');
    page.end(cards[0], 'card-enter');
    assert.deepEqual(extra(cards[0]), []);
});

test('aprovação/rejeição concluída: só o cartão cujo estado mudou é destacado; recarga igual não move nada', () => {
    const page = open();
    const first = [page.card('ana@exemplo.test', 'pending'), page.card('bruno@exemplo.test', 'pending'), page.card('carla@exemplo.test', 'approved')];
    page.render(first);
    first.forEach((c) => page.end(c, 'card-enter'));

    const second = [page.card('ana@exemplo.test', 'approved'), page.card('bruno@exemplo.test', 'pending'), page.card('carla@exemplo.test', 'approved')];
    page.render(second);
    assert.deepEqual(second.map(extra), [['is-updated'], [], []]);
    page.end(second[0], 'card-updated');
    assert.deepEqual(extra(second[0]), []);

    const third = [page.card('ana@exemplo.test', 'approved'), page.card('bruno@exemplo.test', 'rejected')];
    page.render(third);
    assert.deepEqual(third.map(extra), [[], ['is-updated']]);
});

test('troca de filtro: quem não estava na tela entra; quem já estava fica parado', () => {
    const page = open();
    page.render([page.card('ana@exemplo.test', 'pending')]);
    const all = [page.card('ana@exemplo.test', 'pending'), page.card('davi@exemplo.test', 'rejected')];
    page.render(all);
    assert.deepEqual(all.map(extra), [[], ['is-entering']]);
    assert.equal(all[1].props['--enter-index'], '0');
    page.render([]); // filtro sem resultado
    const back = [page.card('ana@exemplo.test', 'pending')];
    page.render(back);
    assert.deepEqual(extra(back[0]), ['is-entering']);
});

test('login → painel: a tela que aparece entra suave; o aviso do painel também; o módulo não mostra nem esconde nada', () => {
    const page = open();
    page.gate.classList.add('hidden'); page.observerOf(page.gate).notify([]);
    page.panel.classList.remove('hidden'); page.observerOf(page.panel).notify([]);
    assert.equal(page.panel.classList.contains('is-entering-view'), true);
    assert.equal(page.gate.classList.contains('is-entering-view'), false);
    page.end(page.panel, 'view-enter');
    assert.equal(page.panel.classList.contains('is-entering-view'), false);

    page.error.classList.remove('hidden'); page.observerOf(page.error).notify([]);
    assert.equal(page.error.classList.contains('is-entering'), true);
    page.observerOf(page.error).notify([]); // texto trocado, continua visível
    page.end(page.error, 'notice-enter');
    assert.equal(page.error.classList.contains('is-entering'), false);
    assert.deepEqual([page.gate, page.panel, page.error].map((el) => el.classList.contains('hidden')), [true, false, false]);
});

test('botões e filtros: onda no toque; botão desabilitado não anima nem é habilitado', () => {
    const page = open();
    page.env.doc.dispatch('pointerdown', { target: page.tab, clientX: 30, clientY: 30 });
    assert.equal(page.tab.classList.contains('is-pressed'), true);
    assert.deepEqual([page.tab.props['--press-x'], page.tab.props['--press-y']], ['20px', '10px']);
    page.end(page.tab, 'press-wave');
    assert.equal(page.tab.classList.contains('is-pressed'), false);

    page.env.doc.dispatch('pointerdown', { target: page.submit, clientX: 1, clientY: 1 });
    assert.equal(page.submit.classList.contains('is-pressed'), false);
    assert.equal(page.submit.disabled, true, 'o formulário de acesso continua bloqueado até o A1 liberar');
});

test('prefers-reduced-motion: nenhuma classe de animação', () => {
    const page = open({ reducedMotion: true });
    const cards = [page.card('ana@exemplo.test', 'pending')];
    page.render(cards);
    page.render([page.card('ana@exemplo.test', 'approved')]);
    page.panel.classList.remove('hidden'); page.observerOf(page.panel).notify([]);
    page.env.doc.dispatch('pointerdown', { target: page.tab, clientX: 1, clientY: 1 });
    const all = [page.panel, page.tab, ...page.list.children, ...cards];
    assert.ok(all.every((el) => !el.classList.list.some((c) => c.startsWith('is-'))));
});

test('sem MutationObserver o módulo não quebra; ao sair da página tudo é desligado', () => {
    open({ mutationObserver: false });
    const page = open();
    page.stop();
    assert.ok(page.env.mos.every((mo) => mo.disconnected));
    assert.equal(page.env.doc.count('pointerdown') + page.env.doc.count('animationend'), 0);
});

// Guardada no cache de voltar/avançar (bfcache), a página volta inteira no botão Voltar: o módulo continua ativo.
test('voltar pelo bfcache: observers e ouvintes continuam; página descartada: tudo desligado', () => {
    const page = open();
    page.env.win.dispatch('pagehide', { persisted: true });
    page.env.win.dispatch('pageshow', { persisted: true });
    assert.ok(page.env.mos.every((mo) => !mo.disconnected));
    assert.ok(page.env.doc.count('pointerdown') > 0);
    page.render([page.card('a@b.c', 'pending')]);
    assert.ok(page.list.children[0].classList.contains('is-entering'), 'o cartão novo ainda entra animado');

    const leaving = open();
    leaving.env.win.dispatch('pagehide', { persisted: false });
    assert.ok(leaving.env.mos.every((mo) => mo.disconnected));
    assert.equal(leaving.env.doc.count('pointerdown') + leaving.env.doc.count('animationend'), 0);
});

test('estático: módulo isolado de sessão, rede e aprovações; CSS com redução de movimento e sem laços', async () => {
    const read = (path) => readFile(new URL(`../../admin/${path}`, import.meta.url), 'utf-8');
    const source = await read('js/motion.js');
    assert.doesNotMatch(source, /^import /m, 'não importa nenhum módulo do painel');
    assert.doesNotMatch(source, /fetch\(|XMLHttpRequest|localStorage|sessionStorage|setInterval|setTimeout|location\.|\.disabled\s*=|\.value\b|innerHTML|\.click\(|\.remove\('hidden'\)|\.add\('hidden'\)/);
    const html = await read('index.html');
    assert.ok(html.indexOf('js/app.js') < html.indexOf('js/motion.js'));
    // cache: todo CSS/JS local do index.html leva a mesma versão (?v=), para HTML novo nunca casar com recurso antigo
    const refs = [...html.matchAll(/(?:href|src)="((?:css|js)\/[^"]+)"/g)].map((m) => m[1]);
    const versions = new Set(refs.map((ref) => (ref.match(/\?v=(\d{8})$/) ?? [])[1]));
    assert.ok(refs.length >= 4 && versions.size === 1 && !versions.has(undefined), `versões: ${refs.join(' ')}`);
    assert.match(html, /id="login-password"[^>]* disabled>/, 'proteção do A1 contra envio nativo intacta');
    const css = (await read('css/admin.css')).replace(/\/\*[\s\S]*?\*\//g, '');
    assert.match(css, /@media \(prefers-reduced-motion: reduce\) \{\s*\*, \*::before, \*::after \{ animation: none !important; transition: none !important; \}/);
    assert.doesNotMatch(css, /infinite/);
});
