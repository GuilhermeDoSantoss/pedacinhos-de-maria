/**
 * V1 — movimento da Landing (js/motion.js REAL, navegador mínimo de tests/support/motionEnv.mjs).
 * O que se garante: nada fica escondido sem JavaScript/observer/com "reduzir movimento"; as entradas acontecem
 * uma vez e os observers são desligados; o toque dá retorno; nada sobra depois de sair da página.
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { El, makeEnv } from '../support/motionEnv.mjs';

let run = 0;
async function loadLanding(options = {}, { breakIt = false } = {}) {
    const env = makeEnv(options);
    const { body } = env;
    const header = new El('header', { classes: ['site-header'], parent: body });
    const nav = new El('nav', { classes: ['site-header__nav'], parent: header });
    const linkSobre = new El('a', { attrs: { href: '#sobre' }, parent: nav });
    const linkComo = new El('a', { attrs: { href: '#como-funciona' }, parent: nav });
    const hero = new El('div', { classes: ['hero__content'], parent: body });
    const heroParts = [1, 2, 3].map(() => new El('p', { parent: hero }));
    const cta = new El('a', { classes: ['btn-primary'], parent: hero });
    const visual = new El('div', { classes: ['hero__visual'], parent: body });
    const grid = new El('div', { parent: body });
    const cards = [1, 2, 3].map(() => new El('article', { classes: ['access-card'], parent: grid }));
    const sobre = new El('section', { attrs: { id: 'sobre' }, parent: body });
    const title = new El('h2', { classes: ['section__title'], parent: sobre });
    const como = new El('section', { attrs: { id: 'como-funciona' }, parent: body });
    const timeline = new El('ol', { parent: como });
    const steps = Array.from({ length: 9 }, () => new El('li', { classes: ['timeline__step'], parent: timeline }));
    if (breakIt) env.doc.querySelector = () => { throw new Error('falha simulada de apresentação'); };
    env.install();
    run += 1;
    await import(`../../landing-page/js/motion.js?v1=${run}`);
    const all = [...heroParts, cta, visual, ...cards, title, ...steps];
    return { env, header, linkSobre, linkComo, heroParts, cta, visual, cards, sobre, como, title, steps, all };
}
const hidden = (el) => el.hasAttribute('data-reveal') && !el.classList.contains('is-visible');

test('sem IntersectionObserver: nada é marcado para entrar, a página fica como o HTML a entrega', async () => {
    const page = await loadLanding({ intersectionObserver: false });
    assert.equal(page.env.html.classList.contains('motion-ready'), false);
    assert.equal(page.all.some((el) => el.hasAttribute('data-reveal')), false);
});

test('prefers-reduced-motion: nenhuma entrada, nenhum observer, nenhum conteúdo escondido', async () => {
    const page = await loadLanding({ reducedMotion: true });
    assert.equal(page.env.html.classList.contains('motion-ready'), false);
    assert.equal(page.all.some(hidden), false);
    assert.equal(page.env.ios.length, 0);
    // o toque também não anima
    page.env.doc.dispatch('pointerdown', { target: page.cta, clientX: 30, clientY: 30 });
    assert.equal(page.cta.classList.contains('is-pressed'), false);
});

test('entradas: elementos marcados, atraso em sequência só entre irmãos e limitado, cada um entra uma vez', async () => {
    const page = await loadLanding();
    const [reveal] = page.env.ios;
    assert.equal(page.env.html.classList.contains('motion-ready'), true);
    assert.deepEqual(page.cards.map((c) => c.props['--reveal-delay']), ['0ms', '70ms', '140ms']);
    assert.equal(page.steps.at(-1).props['--reveal-delay'], '420ms', 'atraso limitado: o 9º passo não espera 560 ms');
    assert.equal(page.title.props['--reveal-delay'], '0ms');
    assert.equal(page.visual.getAttribute('data-reveal'), 'scale');
    assert.ok(page.all.every(hidden), 'antes de aparecer na tela, aguardam a entrada');

    reveal.enter(page.cards[0]);
    assert.equal(page.cards[0].classList.contains('is-visible'), true);
    assert.equal(reveal.observed.has(page.cards[0]), false, 'deixa de ser observado');
    assert.equal(hidden(page.cards[1]), true, 'os outros continuam aguardando');
    reveal.leave(page.cards[1]);
    assert.equal(hidden(page.cards[1]), true);

    // fim da transição: sai do controle do módulo (o hover do card volta a responder sem atraso)
    page.cards[0].dispatch('transitionend', { propertyName: 'opacity' });
    assert.equal(page.cards[0].hasAttribute('data-reveal'), true, 'só a transição de transform encerra a entrada');
    page.cards[0].dispatch('transitionend', { propertyName: 'transform' });
    assert.equal(page.cards[0].hasAttribute('data-reveal'), false);
    assert.equal(page.cards[0].count('transitionend'), 0, 'ouvinte removido');

    reveal.enter(...page.all.filter(hidden));
    assert.equal(page.all.some(hidden), false);
    assert.equal(reveal.disconnected, true, 'sem mais nada a revelar, o observer é desligado');
});

test('"reduzir movimento" ligado depois de a página abrir: tudo aparece na hora e os observers param', async () => {
    const page = await loadLanding();
    page.env.setReducedMotion(true);
    assert.equal(page.env.html.classList.contains('motion-ready'), false);
    assert.equal(page.all.some(hidden), false);
    assert.equal(page.all.some((el) => el.hasAttribute('data-reveal')), false);
    assert.ok(page.env.ios.every((io) => io.disconnected));
});

test('cabeçalho e menu: sombra depois de rolar e link da seção atual, sem ouvinte de scroll', async () => {
    const page = await loadLanding();
    const [, shadow, current] = page.env.ios;
    const sentinel = [...shadow.observed][0];
    assert.equal(sentinel.getAttribute('aria-hidden'), 'true');
    shadow.leave(sentinel);
    assert.equal(page.header.classList.contains('site-header--scrolled'), true);
    shadow.enter(sentinel);
    assert.equal(page.header.classList.contains('site-header--scrolled'), false);

    current.enter(page.como);
    assert.deepEqual([page.linkSobre, page.linkComo].map((l) => l.classList.contains('is-current')), [false, true]);
    current.enter(page.sobre);
    assert.deepEqual([page.linkSobre, page.linkComo].map((l) => l.classList.contains('is-current')), [true, false]);
    assert.equal(page.env.win.count('scroll') + page.env.doc.count('scroll'), 0);
});

test('toque num botão: onda a partir do ponto tocado, removida ao fim; fora de botão não faz nada', async () => {
    const page = await loadLanding();
    page.env.doc.dispatch('pointerdown', { target: page.cta, clientX: 40, clientY: 35 });
    assert.equal(page.cta.classList.contains('is-pressed'), true);
    assert.deepEqual([page.cta.props['--press-x'], page.cta.props['--press-y']], ['30px', '15px']);
    page.env.doc.dispatch('animationend', { target: page.cta, animationName: 'press-wave' });
    assert.equal(page.cta.classList.contains('is-pressed'), false);

    page.env.doc.dispatch('pointerdown', { target: page.title, clientX: 1, clientY: 1 });
    assert.equal(page.title.classList.contains('is-pressed'), false);
    assert.equal(page.env.doc.count('pointerdown'), 1, 'um único ouvinte delegado');
});

test('brilho dos cards acompanha o mouse; em tela de toque nenhum ouvinte é criado', async () => {
    const page = await loadLanding();
    page.cards[0].dispatch('pointermove', { clientX: 60, clientY: 50 });
    assert.deepEqual([page.cards[0].props['--glow-x'], page.cards[0].props['--glow-y']], ['50px', '30px']);

    const touch = await loadLanding({ finePointer: false });
    assert.equal(touch.cards.every((c) => c.count('pointermove') === 0), true);
});

test('falha na apresentação não esconde conteúdo', async () => {
    const page = await loadLanding({}, { breakIt: true });
    assert.equal(page.env.html.classList.contains('motion-ready'), false);
    assert.equal(page.all.some(hidden), false);
});

test('ao sair da página: observers desligados e ouvintes removidos', async () => {
    const page = await loadLanding();
    page.env.win.dispatch('pagehide');
    assert.ok(page.env.ios.every((io) => io.disconnected));
    assert.equal(page.env.doc.count('pointerdown') + page.env.doc.count('animationend'), 0);
    assert.equal(page.cards.every((c) => c.count('pointermove') === 0), true);
    assert.equal(page.env.media.listeners.length, 0);
});

// Bug de produção (17/12/2026): ao sair para o Customer App e voltar pelo botão Voltar, o navegador restaura a
// Landing do cache de voltar/avançar (bfcache). O pagehide desligava os observers mesmo nesse caso, e tudo o que
// ainda não tinha entrado ficava com opacity 0 para sempre: a página aparecia vazia até um F5.
test('voltar pelo bfcache: observers continuam ativos e o que ainda não entrou aparece ao rolar', async () => {
    const page = await loadLanding();
    const [reveal] = page.env.ios;
    reveal.enter(...page.heroParts, page.cta);

    page.env.win.dispatch('pagehide', { persisted: true });
    page.env.win.dispatch('pageshow', { persisted: true });
    assert.ok(page.env.ios.every((io) => !io.disconnected), 'a página guardada no bfcache volta com os observers');
    assert.equal(page.env.html.classList.contains('motion-ready'), true, 'as entradas continuam funcionando');

    reveal.enter(...page.all.filter(hidden));
    assert.equal(page.all.some(hidden), false, 'o conteúdo abaixo da dobra aparece ao rolar depois de voltar');
});

test('restaurada sem observers ativos: nada continua escondido', async () => {
    const page = await loadLanding();
    page.env.win.dispatch('pagehide'); // saída comum: limpa tudo
    assert.ok(page.env.ios.every((io) => io.disconnected));
    page.env.win.dispatch('pageshow', { persisted: true }); // e ainda assim a página volta (navegador que a guarde)
    assert.equal(page.env.html.classList.contains('motion-ready'), false);
    assert.equal(page.all.some(hidden), false);
});

test('CSS e HTML: estados escondidos só sob .motion-ready, redução de movimento respeitada, links do K2 intactos', async () => {
    const css = await readFile(new URL('../../landing-page/css/style.css', import.meta.url), 'utf-8');
    const html = await readFile(new URL('../../landing-page/index.html', import.meta.url), 'utf-8');
    const rules = css.replace(/\/\*[\s\S]*?\*\//g, '').match(/[^{}]+\{[^{}]*\}/g);
    for (const rule of rules.filter((r) => /data-reveal/.test(r.split('{')[0]))) {
        assert.match(rule.split('{')[0], /\.motion-ready/, `regra de entrada fora de .motion-ready: ${rule.slice(0, 60)}`);
    }
    assert.match(css, /@media \(prefers-reduced-motion: reduce\) \{\s*\*, \*::before, \*::after \{ animation: none !important; transition: none !important; \}/);
    assert.doesNotMatch(css, /animation:[^;]*infinite/, 'nenhuma animação contínua na Landing');
    assert.ok(html.indexOf('js/app.js') < html.indexOf('js/motion.js'), 'os links (app.js) vêm antes do movimento');
    // cache: todo CSS/JS local do index.html leva a mesma versão (?v=), para HTML novo nunca casar com recurso antigo
    const refs = [...html.matchAll(/(?:href|src)="((?:css|js)\/[^"]+)"/g)].map((m) => m[1]);
    const versions = new Set(refs.map((ref) => (ref.match(/\?v=(\d{8})$/) ?? [])[1]));
    assert.ok(refs.length >= 4 && versions.size === 1 && !versions.has(undefined), `versões: ${refs.join(' ')}`);
    // A meta CSP lista hosts permitidos (as fontes que js/fonts.js carrega), não carrega recurso: fica fora desta checagem.
    const withoutCsp = html.replace(/<meta\s+http-equiv="Content-Security-Policy"[^>]*>/i, '');
    assert.doesNotMatch(withoutCsp, /https?:\/\/(?!www\.w3\.org)/, 'nenhum recurso externo novo no HTML');
    const motion = await readFile(new URL('../../landing-page/js/motion.js', import.meta.url), 'utf-8');
    assert.doesNotMatch(motion, /fetch\(|XMLHttpRequest|localStorage|setInterval|setAttribute\('href'|\.href\s*=|data-link/,
        'movimento não faz rede, não guarda nada e não altera o destino de nenhum link');
});
