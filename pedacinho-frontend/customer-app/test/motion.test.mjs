/**
 * V1 — movimento do Customer App (js/ui/motion.js REAL sobre o index.html REAL, em jsdom).
 * Garante que o módulo é só apresentação: reage ao DOM que o pedido produz, não esconde nada, respeita
 * "reduzir movimento" e não deixa observers, ouvintes ou timers para trás.
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { JSDOM } from 'jsdom';

const { initMotion } = await import('../js/ui/motion.js'); // sem document global: não se inicia sozinho
const html = await readFile(new URL('../index.html', import.meta.url), 'utf-8');
const tick = () => new Promise((resolve) => setTimeout(resolve, 0));

function open({ reducedMotion = false } = {}) {
    const dom = new JSDOM(html, { url: 'http://localhost/' });
    const { window } = dom;
    const media = { matches: reducedMotion };
    window.matchMedia = () => media;
    const timers = [];
    window.setTimeout = (fn, ms) => { timers.push({ fn, ms }); return timers.length; };
    window.clearTimeout = (id) => { if (timers[id - 1]) timers[id - 1].fn = () => {}; };
    const doc = window.document;
    const live = new Set();
    const Native = window.MutationObserver;
    window.MutationObserver = class extends Native {
        observe(...args) { live.add(this); return super.observe(...args); }
        disconnect() { live.delete(this); return super.disconnect(); }
    };
    const stop = initMotion(doc, window);
    const $ = (selector) => doc.querySelector(selector);
    const add = (parent, tag, className, text = '') => {
        const el = doc.createElement(tag); el.className = className; el.textContent = text; parent.append(el); return el;
    };
    const fire = (el, type, init = {}) => { const event = new window.Event(type, { bubbles: true }); Object.assign(event, init); el.dispatchEvent(event); };
    const goTo = (id) => { doc.querySelectorAll('main > .step').forEach((s) => s.classList.toggle('hidden', s.id !== id)); };
    return { window, doc, $, add, fire, goTo, stop, timers, media, live };
}

test('barra de progresso: decorativa, acompanha a etapa visível e não aparece no cardápio', async () => {
    const page = open();
    const progress = page.$('.step-progress');
    const bar = page.$('.step-progress__bar');
    assert.equal(progress.getAttribute('aria-hidden'), 'true');
    assert.equal(progress.parentNode, page.$('main'));
    assert.equal(bar.style.getPropertyValue('--progress'), '0');
    assert.equal(progress.classList.contains('step-progress--active'), false);

    page.goTo('step-extras'); await tick();
    const total = page.doc.querySelectorAll('main > .step').length;
    assert.equal(total, 14, 'nenhuma etapa criada ou removida');
    assert.equal(bar.style.getPropertyValue('--progress'), String(3 / 13));
    assert.equal(progress.classList.contains('step-progress--active'), true);

    page.goTo('step-confirmation'); await tick();
    assert.equal(bar.style.getPropertyValue('--progress'), '1');
    assert.equal(page.$('#step-confirmation').classList.contains('is-celebrating'), true);
    assert.equal(page.doc.querySelectorAll('main > .step:not(.hidden)').length, 1, 'o módulo não mostra nem esconde etapas');
});

test('cards do cardápio entram em sequência uma única vez por lista; a classe sai ao fim da animação', async () => {
    const page = open();
    const list = page.$('#menu-list');
    const cards = Array.from({ length: 11 }, () => page.add(list, 'button', 'meal-card'));
    await tick();
    assert.ok(cards.every((c) => c.classList.contains('is-entering')));
    assert.deepEqual(cards.slice(0, 3).map((c) => c.style.getPropertyValue('--enter-index')), ['0', '1', '2']);
    assert.equal(cards[10].style.getPropertyValue('--enter-index'), '8', 'atraso limitado');

    page.fire(cards[0], 'animationend', { animationName: 'card-enter' });
    assert.equal(cards[0].classList.contains('is-entering'), false);
    page.fire(cards[1], 'animationend', { animationName: 'outra-animacao' });
    assert.equal(cards[1].classList.contains('is-entering'), true);

    // re-renderização (ex.: marcar o acompanhamento escolhido) não repete a entrada
    list.innerHTML = '';
    const again = page.add(list, 'button', 'meal-card');
    await tick();
    assert.equal(again.classList.contains('is-entering'), false);
});

test('escolhas dão retorno imediato: prato por clique, extras/bebidas/tipo/pagamento/consentimento pela mudança do campo', async () => {
    const page = open();
    const card = page.add(page.$('#menu-list'), 'button', 'meal-card');
    page.fire(card, 'click');
    assert.equal(card.classList.contains('is-picked'), true);
    page.fire(card, 'animationend', { animationName: 'pick-pop' });
    assert.equal(card.classList.contains('is-picked'), false);

    for (const selector of ['.order-type-option', '.payment-option', '.consent__option']) {
        const label = page.$(selector);
        page.fire(label.querySelector('input'), 'change');
        assert.equal(label.classList.contains('is-picked'), true, selector);
    }
    // o módulo não marca nem desmarca nada: o consentimento continua como a pessoa deixou
    assert.equal(page.$('#input-whatsapp-consent').checked, false);
    assert.equal(page.doc.querySelector('input[name="payment-method"]:checked'), null);
});

test('total estimado pulsa só quando o valor muda (não na primeira exibição nem em texto repetido)', async () => {
    const page = open();
    const total = page.$('#extras-estimated-total');
    total.textContent = 'Total estimado: R$ 32,00'; await tick();
    assert.equal(total.classList.contains('is-bumped'), false);
    total.textContent = 'Total estimado: R$ 35,00'; await tick();
    assert.equal(total.classList.contains('is-bumped'), true);
    page.fire(total, 'animationend', { animationName: 'total-bump' });
    total.textContent = 'Total estimado: R$ 35,00'; await tick();
    assert.equal(total.classList.contains('is-bumped'), false);
    assert.equal(total.textContent, 'Total estimado: R$ 35,00', 'o módulo nunca altera valores');
});

test('PIX: copiar confirma no botão por um instante; falha ao copiar não confirma; o código não é tocado', async () => {
    const page = open();
    const pix = page.$('#step-pix');
    const code = page.add(pix, 'p', 'pix__code', '000201FICTICIO');
    const button = page.add(pix, 'button', 'btn btn--primary pix__copy', 'Copiar código PIX');
    const feedback = page.add(pix, 'p', 'pix__status');
    feedback.setAttribute('role', 'status');
    await tick();

    page.fire(button, 'click');
    feedback.textContent = 'Código copiado!'; await tick();
    assert.equal(button.classList.contains('is-copied'), true);
    assert.equal(button.textContent, 'Copiar código PIX');
    assert.equal(code.textContent, '000201FICTICIO');
    assert.equal(page.timers.at(-1).ms, 1800);
    page.timers.at(-1).fn();
    assert.equal(button.classList.contains('is-copied'), false);

    page.fire(button, 'click');
    feedback.textContent = 'Não foi possível copiar. Toque e segure no código para copiar.'; await tick();
    assert.equal(button.classList.contains('is-copied'), false);
});

test('PIX: cliques repetidos em copiar não acumulam observers; ao sair nenhum fica ligado', async () => {
    const page = open();
    const pix = page.$('#step-pix');
    const button = page.add(pix, 'button', 'btn btn--primary pix__copy', 'Copiar código PIX');
    page.add(pix, 'p', 'pix__status').setAttribute('role', 'status');
    await tick();
    const before = page.live.size;
    for (let i = 0; i < 5; i++) page.fire(button, 'click'); // a área de transferência nunca respondeu
    assert.equal(page.live.size, before + 1);
    page.stop();
    assert.equal(page.live.size, 0);
});

test('PIX: troca de tela entra suave; a contagem regressiva (texto a cada segundo) não dispara nada', async () => {
    const page = open();
    const pix = page.$('#step-pix');
    const countdown = page.add(pix, 'p', 'pix__countdown', 'Você tem 5:00 para pagar');
    await tick();
    assert.equal(pix.classList.contains('is-swapping'), true);
    page.fire(countdown, 'animationend', { animationName: 'step-enter' });
    assert.equal(pix.classList.contains('is-swapping'), false);

    countdown.textContent = 'Você tem 4:59 para pagar'; await tick();
    assert.equal(pix.classList.contains('is-swapping'), false);
});

test('toque num botão: onda a partir do ponto tocado; botão desabilitado não anima', async () => {
    const page = open();
    const button = page.$('#confirm-meal-continue');
    page.fire(button, 'pointerdown', { clientX: 12, clientY: 8 });
    assert.equal(button.classList.contains('is-pressed'), true);
    assert.equal(button.style.getPropertyValue('--press-x'), '12px');

    const online = page.$('#payment-mode-online'); // começa desabilitado no HTML
    page.fire(online, 'pointerdown', { clientX: 1, clientY: 1 });
    assert.equal(online.classList.contains('is-pressed'), false);
    assert.equal(online.disabled, true, 'o módulo não habilita nada');
});

test('prefers-reduced-motion: nenhuma classe de animação; progresso e conteúdo continuam', async () => {
    const page = open({ reducedMotion: true });
    const card = page.add(page.$('#menu-list'), 'button', 'meal-card');
    page.fire(card, 'click');
    page.fire(page.$('#confirm-meal-continue'), 'pointerdown', { clientX: 1, clientY: 1 });
    page.goTo('step-confirmation'); await tick();
    const animated = page.doc.querySelectorAll('.is-entering, .is-picked, .is-pressed, .is-celebrating, .is-swapping, .is-bumped');
    assert.equal(animated.length, 0);
    assert.equal(page.$('.step-progress__bar').style.getPropertyValue('--progress'), '1');
});

test('ao sair da página: observers, ouvintes e timer encerrados; nada mais reage', async () => {
    const page = open();
    page.stop();
    assert.equal(page.$('.step-progress'), null);
    const card = page.add(page.$('#menu-list'), 'button', 'meal-card');
    page.fire(card, 'click'); await tick();
    assert.equal(card.classList.length, 1);
});

// Guardada no cache de voltar/avançar (bfcache), a página volta inteira no botão Voltar: o módulo continua ativo.
test('voltar pelo bfcache: observers continuam; página descartada: tudo desligado', async () => {
    const page = open();
    const before = page.live.size;
    assert.ok(before > 0);
    page.window.dispatchEvent(new page.window.PageTransitionEvent('pagehide', { persisted: true }));
    page.window.dispatchEvent(new page.window.PageTransitionEvent('pageshow', { persisted: true }));
    assert.equal(page.live.size, before, 'nenhum observer desligado');
    const card = page.add(page.$('#menu-list'), 'article', 'meal-card', 'Feijoada');
    await tick();
    assert.ok(card.classList.contains('is-entering'), 'o card novo ainda entra animado depois de voltar');

    const leaving = open();
    leaving.window.dispatchEvent(new leaving.window.PageTransitionEvent('pagehide', { persisted: false }));
    assert.equal(leaving.live.size, 0);
});

test('estático: módulo isolado do pedido e do pagamento; CSS não esconde conteúdo à espera de JavaScript', async () => {
    const source = await readFile(new URL('../js/ui/motion.js', import.meta.url), 'utf-8');
    assert.doesNotMatch(source, /^import /m, 'não importa nenhum módulo do pedido');
    assert.doesNotMatch(source, /fetch\(|XMLHttpRequest|localStorage|sessionStorage|setInterval|location\.|\.value\b|\.checked\s*=|\.disabled\s*=|innerHTML/);
    assert.ok(html.indexOf('js/main.js') < html.indexOf('js/ui/motion.js'));
    // cache: todo CSS/JS local do index.html leva a mesma versão (?v=), para HTML novo nunca casar com recurso antigo
    const refs = [...html.matchAll(/(?:href|src)="((?:css|js)\/[^"]+)"/g)].map((m) => m[1]);
    const versions = new Set(refs.map((ref) => (ref.match(/\?v=(\d{8})$/) ?? [])[1]));
    assert.ok(refs.length >= 4 && versions.size === 1 && !versions.has(undefined), `versões: ${refs.join(' ')}`);
    const css = (await readFile(new URL('../css/main.css', import.meta.url), 'utf-8')).replace(/\/\*[\s\S]*?\*\//g, '');
    const reset = await readFile(new URL('../css/reset.css', import.meta.url), 'utf-8');
    assert.match(reset, /prefers-reduced-motion: reduce[\s\S]*animation-duration: 0\.01ms !important/);
    // opacity: 0 fora de @keyframes só em enfeites (::after da onda) e na barra de progresso criada pelo próprio JS
    const outside = css.replace(/@keyframes[^{]+\{(?:[^{}]*\{[^{}]*\})*[^{}]*\}/g, '');
    const hiding = (outside.match(/[^{}]+\{[^{}]*opacity:\s*0;[^{}]*\}/g) ?? []).map((r) => r.split('{')[0].trim());
    assert.deepEqual(hiding.filter((s) => !/::after|\.step-progress|input$/.test(s)), []);
    const infinite = css.match(/[^{}]+\{[^{}]*infinite[^{}]*\}/g).map((r) => r.split('{')[0].trim());
    assert.deepEqual(infinite, ['#menu-loading::before,\n#step-pix > .step__subtitle:only-child::before'], 'animação contínua só no indicador de espera');
});
