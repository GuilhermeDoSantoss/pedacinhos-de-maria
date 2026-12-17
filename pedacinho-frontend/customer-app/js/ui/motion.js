/**
 * V1 — movimento e microinterações do Customer App. SÓ apresentação.
 *
 * Este módulo não importa nem altera nenhum módulo do pedido ou do pagamento: ele observa o DOM que eles produzem
 * e acrescenta classes de animação (o movimento em si é CSS, transform/opacity). Não faz rede, não lê nem grava
 * dados do pedido e não cria etapas. Se ele não carregar, o pedido funciona igual, só sem as animações.
 *
 *  - com "reduzir movimento" nenhuma classe de animação é aplicada (a barra de progresso continua, sem transição);
 *  - um ouvinte delegado por tipo de evento; observers e o único timer são desligados ao sair da página;
 *  - nada é animado em elemento que já saiu do DOM.
 */
const ENTERING = '.meal-card, .side-dish-card, .drink-card, .extra-item';
const PRESSABLE = '.btn, .payment-mode';
const PICKABLE_CLICK = '.meal-card, .side-dish-card';
const PICKABLE_CHANGE = '.extra-item, .drink-card, .order-type-option, .payment-option, .consent__option';
const LISTS = ['#menu-list', '#side-dish-list', '#extras-list', '#drinks-list'];
const TOTALS = ['#extras-estimated-total', '#drinks-estimated-total'];
const ONE_SHOT = { 'card-enter': 'is-entering', 'pick-pop': 'is-picked', 'total-bump': 'is-bumped', 'press-wave': 'is-pressed' };
const MAX_STAGGER = 8;
const COPIED_MS = 1800;

export function initMotion(doc = document, win = window) {
    const observers = [];
    const cleanups = [];
    const motionQuery = win.matchMedia ? win.matchMedia('(prefers-reduced-motion: reduce)') : null;
    const reduced = () => Boolean(motionQuery && motionQuery.matches);
    const closest = (target, selector) => (target && target.closest ? target.closest(selector) : null);
    const listen = (target, type, handler, options) => {
        target.addEventListener(type, handler, options);
        cleanups.push(() => target.removeEventListener(type, handler, options));
    };
    const observe = (target, options, callback) => {
        if (!target || typeof win.MutationObserver !== 'function') return;
        const observer = new win.MutationObserver(callback);
        observer.observe(target, options);
        observers.push(observer);
    };

    /** Aplica uma animação de uma vez só; a classe sai em animationend (ouvinte delegado abaixo). */
    function play(el, className) {
        if (!el || !el.isConnected || reduced()) return;
        el.classList.remove(className);
        void el.offsetWidth; // reinicia quando a mesma animação é pedida em seguida
        el.classList.add(className);
    }

    listen(doc, 'animationend', (event) => {
        const className = ONE_SHOT[event.animationName];
        if (className && event.target.classList) event.target.classList.remove(className);
    });

    // Toque/clique: onda a partir do ponto tocado.
    listen(doc, 'pointerdown', (event) => {
        const el = closest(event.target, PRESSABLE);
        if (!el || el.disabled || reduced()) return;
        const box = el.getBoundingClientRect();
        el.style.setProperty('--press-x', `${event.clientX - box.left}px`);
        el.style.setProperty('--press-y', `${event.clientY - box.top}px`);
        play(el, 'is-pressed');
    }, { passive: true });

    // Escolha de prato/acompanhamento (clique) e de extras, bebidas, tipo e pagamento (mudança do campo).
    listen(doc, 'click', (event) => {
        play(closest(event.target, PICKABLE_CLICK), 'is-picked');
        const copyButton = closest(event.target, '.pix__copy');
        if (copyButton) watchCopy(copyButton);
    });
    listen(doc, 'change', (event) => play(closest(event.target, PICKABLE_CHANGE), 'is-picked'));

    // Cards carregados do cardápio: entram em sequência, uma vez por lista (re-renderizar a seleção não repete).
    const entered = new Set();
    for (const selector of LISTS) {
        const list = doc.querySelector(selector);
        observe(list, { childList: true, subtree: true }, () => {
            if (entered.has(list)) return;
            const cards = list.querySelectorAll(ENTERING);
            if (cards.length === 0) return;
            entered.add(list);
            cards.forEach((card, index) => {
                card.style.setProperty('--enter-index', String(Math.min(index, MAX_STAGGER)));
                play(card, 'is-entering');
            });
        });
    }

    // Total estimado: um "pulso" curto quando o valor muda.
    for (const selector of TOTALS) {
        const total = doc.querySelector(selector);
        let last = total ? total.textContent : '';
        observe(total, { childList: true, characterData: true, subtree: true }, () => {
            if (total.textContent === last) return;
            const first = last === '';
            last = total.textContent;
            if (!first) play(total, 'is-bumped');
        });
    }

    // Barra de progresso do pedido e chegada à confirmação: acompanham qual etapa está visível.
    const steps = Array.from(doc.querySelectorAll('main > .step'));
    const main = doc.querySelector('main');
    if (main && steps.length > 1) {
        const progress = doc.createElement('div');
        progress.className = 'step-progress';
        progress.setAttribute('aria-hidden', 'true'); // decorativa: o título de cada etapa já diz onde a pessoa está
        const bar = doc.createElement('div');
        bar.className = 'step-progress__bar';
        progress.append(bar);
        main.prepend(progress);
        cleanups.push(() => progress.remove());
        let current = -1;
        const update = () => {
            const index = steps.findIndex((step) => !step.classList.contains('hidden'));
            if (index === current || index < 0) return;
            current = index;
            bar.style.setProperty('--progress', String(index / (steps.length - 1)));
            progress.classList.toggle('step-progress--active', index > 0);
            if (steps[index].id === 'step-confirmation') play(steps[index], 'is-celebrating');
        };
        steps.forEach((step) => observe(step, { attributes: true, attributeFilter: ['class'] }, update));
        update();
    }

    // Tela do PIX: quando o conteúdo é trocado (aguardando → expirado → novo código), o novo entra suave.
    // Só filhos diretos: a contagem regressiva muda texto a cada segundo e não deve disparar nada.
    const pix = doc.querySelector('#step-pix');
    observe(pix, { childList: true }, () => play(pix, 'is-swapping'));
    listen(doc, 'animationend', (event) => {
        if (pix && event.animationName === 'step-enter' && event.target.parentNode === pix) pix.classList.remove('is-swapping');
    });

    // Código PIX copiado: o botão confirma por um instante. O texto de resultado continua sendo o do pixPayment.js.
    let copiedTimer = null;
    let copyObserver = null; // no máximo um por vez: cliques repetidos substituem o anterior, não acumulam
    function watchCopy(button) {
        const feedback = button.parentNode ? button.parentNode.querySelector('[role="status"]') : null;
        if (!feedback || typeof win.MutationObserver !== 'function') return;
        if (copyObserver) copyObserver.disconnect();
        const observer = new win.MutationObserver(() => {
            observer.disconnect();
            if (copyObserver === observer) copyObserver = null;
            if (!button.isConnected || !/copiado/i.test(feedback.textContent)) return;
            button.classList.add('is-copied');
            win.clearTimeout(copiedTimer);
            copiedTimer = win.setTimeout(() => button.classList.remove('is-copied'), COPIED_MS);
        });
        observer.observe(feedback, { childList: true, characterData: true, subtree: true });
        copyObserver = observer;
    }
    cleanups.push(() => { win.clearTimeout(copiedTimer); if (copyObserver) copyObserver.disconnect(); copyObserver = null; });

    // Acompanhamento ao vivo: o selo de status dá um pulso quando muda (Recebido → Em preparo → Pronto).
    observe(doc.querySelector('#step-confirmation'), { subtree: true, attributes: true, attributeFilter: ['data-status'] }, (records) => {
        for (const record of records) play(record.target, 'is-updated');
    });
    listen(doc, 'animationend', (event) => {
        if (event.animationName === 'copied-pop' && event.target.classList) event.target.classList.remove('is-updated');
    });

    const stop = () => {
        observers.splice(0).forEach((observer) => observer.disconnect());
        cleanups.splice(0).forEach((cleanup) => cleanup());
    };
    // Indo para o cache de voltar/avançar (bfcache, persisted = true), a página volta INTEIRA no botão Voltar, com o
    // mesmo DOM: desligar tudo aqui deixava a página restaurada sem observers (na cozinha, sem os contadores das
    // colunas). Só se limpa quando a página é descartada de verdade.
    win.addEventListener('pagehide', (event) => { if (!(event && event.persisted)) stop(); });
    return stop;
}

if (typeof document !== 'undefined' && typeof window !== 'undefined') {
    try {
        initMotion();
    } catch {
        // Falha de apresentação nunca pode atrapalhar o pedido.
    }
}
