/**
 * V1 — movimento da Kitchen (js/ui/motion.js REAL, navegador mínimo de tests/support/motionEnv.mjs).
 * O módulo só observa o quadro: estes testes garantem que ele anuncia pedido novo e mudança de coluna uma vez,
 * mantém o contador, não repete animação em ressincronização, respeita "reduzir movimento" e não toca em
 * pedidos, sessão ou rede (K1–K4 continuam nos testes próprios, que nem carregam este arquivo).
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { El, makeEnv } from '../support/motionEnv.mjs';

const { initMotion } = await import('../../kitchen-dashboard/js/ui/motion.js'); // sem document global: não se inicia sozinho
const COLUMNS = ['column-waiting', 'column-preparing', 'column-ready', 'column-delivered'];

function open(options = {}) {
    const env = makeEnv(options);
    const views = {};
    for (const [id, hidden] of [['auth-gate', false], ['shift-gate', true], ['board', true]]) {
        views[id] = new El('div', { attrs: { id }, classes: hidden ? ['hidden'] : [], parent: env.body });
    }
    const header = new El('header', { classes: ['board__header'], parent: views.board });
    const notice = new El('p', { attrs: { id: 'board-error' }, classes: ['board-error', 'hidden'], parent: views.board });
    const lists = {}; const titles = {};
    for (const id of COLUMNS) {
        const column = new El('section', { attrs: { id }, classes: ['column'], parent: views.board });
        titles[id] = new El('h2', { classes: ['column__title'], parent: column });
        lists[id] = new El('div', { classes: ['column__list'], parent: column });
    }
    const stop = initMotion(env.doc, env.win);
    const [boardObserver] = env.mos;
    const observerOf = (el) => env.mos.find((mo) => mo.targets.some((t) => t.target === el));
    const ticket = (code) => { const el = new El('article', { classes: ['ticket'] }); el.dataset.orderCode = code; return el; };
    /** Como o ColumnManager faz: remove/insere e o navegador entrega as mudanças juntas ao observer. */
    const mutate = (changes) => {
        const records = [];
        for (const { add = [], remove = [], column, prepend = false } of changes) {
            remove.forEach((el) => el.remove());
            add.forEach((el) => (prepend ? lists[column].prepend(el) : lists[column].append(el)));
            add.forEach((el) => { el.isConnected = true; });
            records.push({ target: lists[column], addedNodes: add, removedNodes: remove });
        }
        boardObserver.notify(records);
    };
    const count = (id) => titles[id].querySelector('.column__count');
    const end = (el, animationName) => env.doc.dispatch('animationend', { target: el, animationName });
    return { env, views, header, notice, lists, titles, stop, ticket, mutate, count, end, observerOf };
}
const classes = (el) => el.classList.list.filter((c) => c !== 'ticket').sort();

test('contador por coluna: criado no título, acompanha o quadro e descreve a quantidade', () => {
    const page = open();
    assert.deepEqual(COLUMNS.map((id) => page.count(id).textContent), ['0', '0', '0', '0']);
    const [a, b] = [page.ticket('PM-A'), page.ticket('PM-B')];
    page.mutate([{ column: 'column-waiting', add: [a, b] }]);
    assert.equal(page.count('column-waiting').textContent, '2');
    assert.equal(page.count('column-waiting').getAttribute('aria-label'), '2 pedidos');
    assert.equal(page.count('column-waiting').classList.contains('is-bumped'), true);
    page.end(page.count('column-waiting'), 'count-bump');
    assert.equal(page.count('column-waiting').classList.contains('is-bumped'), false);

    page.mutate([{ column: 'column-waiting', remove: [b] }]);
    assert.equal(page.count('column-waiting').getAttribute('aria-label'), '1 pedido');
    assert.equal(page.count('column-preparing').classList.contains('is-bumped'), false, 'coluna que não mudou não pulsa');
});

test('carga da lista: tickets entram em sequência, sem serem anunciados como pedido novo', () => {
    const page = open();
    const tickets = Array.from({ length: 12 }, (_, i) => page.ticket(`PM-${i}`));
    page.mutate([{ column: 'column-waiting', add: tickets.slice(0, 7) }, { column: 'column-preparing', add: tickets.slice(7) }]);
    assert.ok(tickets.every((t) => classes(t).join() === 'is-entering'));
    assert.deepEqual(tickets.slice(0, 3).map((t) => t.props['--enter-index']), ['0', '1', '2']);
    assert.equal(tickets[11].props['--enter-index'], '8', 'atraso limitado');
    page.end(tickets[0], 'ticket-enter');
    assert.deepEqual(classes(tickets[0]), []);
});

test('pedido novo pelo WebSocket: destaque de novo, uma única vez', () => {
    const page = open();
    const order = page.ticket('PM-NOVO');
    page.mutate([{ column: 'column-waiting', add: [order] }]);
    assert.deepEqual(classes(order), ['is-new']);
    page.end(order, 'ticket-enter');
    assert.deepEqual(classes(order), ['is-new'], 'o contorno de novo dura além da entrada');
    page.end(order, 'ticket-new');
    assert.deepEqual(classes(order), [], 'e some: nada fica piscando');
});

test('mudança de coluna: o ticket recriado na coluna nova é destacado como movido, não como novo', () => {
    const page = open();
    const before = page.ticket('PM-A');
    page.mutate([{ column: 'column-waiting', add: [before] }]);
    const after = page.ticket('PM-A');
    page.mutate([{ column: 'column-waiting', remove: [before] }, { column: 'column-preparing', add: [after], prepend: true }]);
    assert.deepEqual(classes(after), ['is-moved']);
    assert.deepEqual([page.count('column-waiting').textContent, page.count('column-preparing').textContent], ['0', '1']);
    page.end(after, 'ticket-moved');
    assert.deepEqual(classes(after), []);
});

test('ressincronização e recarga: o mesmo pedido recriado na mesma coluna não é anunciado de novo', () => {
    const page = open();
    const first = [page.ticket('PM-A'), page.ticket('PM-B')];
    page.mutate([{ column: 'column-ready', add: first }]);
    first.forEach((t) => page.end(t, 'ticket-new'));
    const again = [page.ticket('PM-A'), page.ticket('PM-B')];
    page.mutate([{ column: 'column-ready', remove: first, add: again }]);
    assert.deepEqual(again.map(classes), [[], []]);
    assert.equal(page.count('column-ready').textContent, '2');

    // pedido que saiu do quadro (cancelado/entregue em outra tela) e volta depois é tratado como novo
    page.mutate([{ column: 'column-ready', remove: [again[1]] }]);
    const back = page.ticket('PM-B');
    page.mutate([{ column: 'column-waiting', add: [back] }]);
    assert.deepEqual(classes(back), ['is-new']);
});

test('aviso do quadro: entra suave; quando some (reconexão + pedidos recarregados), uma faixa passa uma vez', () => {
    const page = open();
    const observer = page.observerOf(page.notice);
    page.notice.classList.remove('hidden'); observer.notify([]);
    assert.equal(page.notice.classList.contains('is-entering'), true);
    assert.equal(page.views.board.classList.contains('board--synced'), false);
    observer.notify([]); // texto do aviso trocado, continua visível: nada novo
    page.end(page.notice, 'notice-enter');
    assert.equal(page.notice.classList.contains('is-entering'), false);

    page.notice.classList.add('hidden'); observer.notify([]);
    assert.equal(page.views.board.classList.contains('board--synced'), true);
    page.end(page.header, 'synced-sweep');
    assert.equal(page.views.board.classList.contains('board--synced'), false);
    assert.equal(page.notice.classList.contains('hidden'), true, 'o módulo nunca mostra nem esconde o aviso');
});

test('troca de tela: a tela que aparece entra suave; o módulo não mostra nem esconde telas', () => {
    const page = open();
    page.views['auth-gate'].classList.add('hidden'); page.observerOf(page.views['auth-gate']).notify([]);
    page.views['shift-gate'].classList.remove('hidden'); page.observerOf(page.views['shift-gate']).notify([]);
    assert.equal(page.views['shift-gate'].classList.contains('is-entering-view'), true);
    assert.equal(page.views['auth-gate'].classList.contains('is-entering-view'), false);
    assert.deepEqual(['auth-gate', 'shift-gate', 'board'].map((id) => page.views[id].classList.contains('hidden')), [true, false, true]);
});

test('botões: onda no toque e confirmação de clique no botão de avançar; desabilitado não anima', () => {
    const page = open();
    const order = page.ticket('PM-A');
    const action = new El('button', { classes: ['ticket__action'], parent: order });
    const optout = new El('button', { classes: ['ticket__optout-button'], parent: order });
    optout.disabled = true;
    page.env.doc.dispatch('pointerdown', { target: action, clientX: 30, clientY: 30 });
    page.env.doc.dispatch('click', { target: action });
    assert.deepEqual(action.classList.list.sort(), ['is-pressed', 'is-sent', 'ticket__action']);
    assert.deepEqual([action.props['--press-x'], action.props['--press-y']], ['20px', '10px']);
    page.end(action, 'press-wave'); page.end(action, 'action-sent');
    assert.deepEqual(action.classList.list, ['ticket__action']);
    assert.equal(action.disabled, false, 'o módulo não habilita nem desabilita botões');

    page.env.doc.dispatch('pointerdown', { target: optout, clientX: 1, clientY: 1 });
    assert.equal(optout.classList.contains('is-pressed'), false);
});

test('prefers-reduced-motion: nenhuma classe de animação; o contador (informação) continua', () => {
    const page = open({ reducedMotion: true });
    const tickets = [page.ticket('PM-A'), page.ticket('PM-B'), page.ticket('PM-C'), page.ticket('PM-D')];
    page.mutate([{ column: 'column-waiting', add: tickets }]);
    page.mutate([{ column: 'column-ready', add: [page.ticket('PM-E')] }]);
    page.notice.classList.remove('hidden'); page.observerOf(page.notice).notify([]);
    assert.ok(tickets.every((t) => classes(t).length === 0));
    assert.equal(page.notice.classList.contains('is-entering'), false);
    assert.deepEqual([page.count('column-waiting').textContent, page.count('column-ready').textContent], ['4', '1']);
    assert.equal(page.count('column-waiting').classList.contains('is-bumped'), false);
});

test('sem MutationObserver o módulo não quebra; ao sair da página tudo é desligado', () => {
    const bare = open({ mutationObserver: false });
    assert.equal(bare.count('column-waiting').textContent, '0');

    const page = open();
    page.stop();
    assert.ok(page.env.mos.every((mo) => mo.disconnected));
    assert.equal(page.env.doc.count('pointerdown') + page.env.doc.count('click') + page.env.doc.count('animationend'), 0);
    assert.equal(page.count('column-waiting'), null, 'contadores removidos');
});

// Bug encontrado em 17/12/2026: guardada no cache de voltar/avançar (bfcache), a página volta INTEIRA no botão
// Voltar. O pagehide desligava o módulo mesmo assim e removia os contadores das colunas: ao voltar, a cozinha
// ficava sem contadores e eles não acompanhavam mais o quadro.
test('voltar pelo bfcache: contadores continuam no título e acompanhando o quadro', () => {
    const page = open();
    page.mutate([{ column: 'column-waiting', add: [page.ticket('PM-A')] }]);
    page.env.win.dispatch('pagehide', { persisted: true });
    page.env.win.dispatch('pageshow', { persisted: true });
    assert.ok(page.env.mos.every((mo) => !mo.disconnected), 'observers continuam ativos');
    assert.equal(page.count('column-waiting').textContent, '1');
    page.mutate([{ column: 'column-waiting', add: [page.ticket('PM-B')] }]);
    assert.equal(page.count('column-waiting').textContent, '2', 'o contador acompanha o quadro depois de voltar');

    const leaving = open();
    leaving.env.win.dispatch('pagehide', { persisted: false }); // página descartada: aí sim limpa tudo
    assert.ok(leaving.env.mos.every((mo) => mo.disconnected));
    assert.equal(leaving.count('column-waiting'), null);
});

test('estático: módulo isolado de pedidos, sessão e rede; CSS sem laços no quadro e com redução de movimento', async () => {
    const read = (path) => readFile(new URL(`../../kitchen-dashboard/${path}`, import.meta.url), 'utf-8');
    const source = await read('js/ui/motion.js');
    assert.doesNotMatch(source, /^import /m, 'não importa nenhum módulo do painel');
    assert.doesNotMatch(source, /fetch\(|WebSocket|XMLHttpRequest|localStorage|sessionStorage|setInterval|setTimeout|location\.|\.disabled\s*=|innerHTML|\.remove\('hidden'\)|\.add\('hidden'\)/);
    const html = await read('index.html');
    assert.ok(html.indexOf('js/dashboard.js') < html.indexOf('js/ui/motion.js'));
    // cache: todo CSS/JS local do index.html leva a mesma versão (?v=), para HTML novo nunca casar com recurso antigo
    const refs = [...html.matchAll(/(?:href|src)="((?:css|js)\/[^"]+)"/g)].map((m) => m[1]);
    const versions = new Set(refs.map((ref) => (ref.match(/\?v=(\d{8})$/) ?? [])[1]));
    assert.ok(refs.length >= 4 && versions.size === 1 && !versions.has(undefined), `versões: ${refs.join(' ')}`);
    const css = (await read('css/dashboard.css')).replace(/\/\*[\s\S]*?\*\//g, '');
    assert.match(css, /@media \(prefers-reduced-motion: reduce\) \{\s*\*, \*::before, \*::after \{ animation: none !important; transition: none !important; \}/);
    assert.doesNotMatch(css, /infinite/, 'nenhuma animação em laço na cozinha');
    // nenhuma animação mexe em tamanho ou posição de botão: as de botão só usam filter/opacity e o enfeite ::after
    const keyframes = Object.fromEntries([...css.matchAll(/@keyframes ([\w-]+) \{((?:[^{}]*\{[^{}]*\})*)\s*\}/g)].map((m) => [m[1], m[2]]));
    assert.doesNotMatch(keyframes['action-sent'], /transform|width|height|margin|padding/);
    assert.match(css, /\.ticket__action\.is-sent \{ animation: action-sent/);
});
