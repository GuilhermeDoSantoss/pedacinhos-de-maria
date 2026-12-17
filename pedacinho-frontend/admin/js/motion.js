/**
 * V1 — movimento e microinterações do Admin. SÓ apresentação.
 *
 * Este módulo não importa nem altera app.js, adminGate.js, usersView.js, usersApi.js ou a sessão (A1): ele OBSERVA
 * a tela que esses módulos produzem e acrescenta classes de animação. Não faz rede, não lê token, não habilita
 * formulário, não aprova nem rejeita ninguém. Se não carregar, o painel funciona igual.
 *
 * Cada animação acontece uma vez e a classe é removida ao terminar; com "reduzir movimento" nenhuma classe é
 * aplicada. Observers e ouvintes são desligados ao sair da página.
 */
const PRESSABLE = '.btn, .filter-tab';
const ONE_SHOT = {
    'press-wave': 'is-pressed', 'card-enter': 'is-entering', 'card-updated': 'is-updated',
    'view-enter': 'is-entering-view', 'notice-enter': 'is-entering',
};
const VIEWS = ['#login-gate', '#panel'];
const MAX_STAGGER = 8;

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

    function play(el, className) {
        if (!el || el.isConnected === false || reduced()) return;
        el.classList.remove(className);
        void el.offsetWidth; // reinicia quando a mesma animação é pedida em seguida
        el.classList.add(className);
    }

    listen(doc, 'animationend', (event) => {
        const className = ONE_SHOT[event.animationName];
        if (className && event.target.classList) event.target.classList.remove(className);
    });

    listen(doc, 'pointerdown', (event) => {
        const el = closest(event.target, PRESSABLE);
        if (!el || el.disabled || reduced()) return;
        const box = el.getBoundingClientRect();
        el.style.setProperty('--press-x', `${event.clientX - box.left}px`);
        el.style.setProperty('--press-y', `${event.clientY - box.top}px`);
        play(el, 'is-pressed');
    }, { passive: true });

    // ---- Lista de funcionários ----
    // Guarda, só em memória e só para escolher a animação, o estado com que cada cartão foi exibido por último:
    // cartão que volta com outro estado (aprovado/rejeitado agora) é destacado; cartão que não estava na tela entra
    // em sequência; cartão igual ao que já estava (recarga) não se move.
    const list = doc.querySelector('#users-list');
    let shown = new Map();
    const read = (card) => {
        const email = card.querySelector('.user-card__email');
        const badge = card.querySelector('.status-badge');
        return { key: email ? email.textContent : '', status: badge ? badge.className : '' };
    };
    observe(list, { childList: true }, () => {
        const next = new Map();
        let index = 0;
        for (const card of Array.from(list.children ?? [])) {
            if (!card.classList || !card.classList.contains('user-card')) continue;
            const { key, status } = read(card);
            next.set(key, status);
            if (card.dataset && card.dataset.motionSeen) continue; // o mesmo elemento, já tratado
            if (card.dataset) card.dataset.motionSeen = '1';
            const before = shown.get(key);
            if (before === undefined) {
                card.style.setProperty('--enter-index', String(Math.min(index++, MAX_STAGGER)));
                play(card, 'is-entering');
            } else if (before !== status) {
                play(card, 'is-updated');
            }
        }
        shown = next;
    });

    // ---- Aviso do painel e troca de tela (login ↔ painel) ----
    const watchShown = (el, className) => {
        if (!el) return;
        let visible = !el.classList.contains('hidden');
        observe(el, { attributes: true, attributeFilter: ['class'] }, () => {
            const now = !el.classList.contains('hidden');
            if (now === visible) return;
            visible = now;
            if (now) play(el, className);
        });
    };
    watchShown(doc.querySelector('#panel-error'), 'is-entering');
    for (const selector of VIEWS) watchShown(doc.querySelector(selector), 'is-entering-view');

    const stop = () => {
        observers.splice(0).forEach((observer) => observer.disconnect());
        cleanups.splice(0).forEach((cleanup) => cleanup());
        shown.clear();
    };
    // Indo para o cache de voltar/avançar (bfcache, persisted = true), a página volta INTEIRA no botão Voltar, com o
    // mesmo DOM: desligar tudo aqui deixava a página restaurada sem observers (na cozinha, sem os contadores das
    // colunas). Só se limpa quando a página é descartada de verdade.
    win.addEventListener('pagehide', (event) => { if (!(event && event.persisted)) stop(); });
    return stop;
}

if (typeof document !== 'undefined' && typeof window !== 'undefined' && typeof window.addEventListener === 'function') {
    try {
        initMotion();
    } catch {
        // Falha de apresentação nunca pode atrapalhar a administração.
    }
}
