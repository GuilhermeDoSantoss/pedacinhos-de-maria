/**
 * V1 — movimento e microinterações da Landing. SÓ apresentação: não toca nos links (app.js), não faz rede e não
 * guarda nada. O movimento em si é CSS (transform/opacity); aqui só se decide QUANDO ele acontece.
 *
 * Regras:
 *  - nada fica escondido se este arquivo não rodar: os estados iniciais do CSS só valem sob <html class="motion-ready">,
 *    e essa classe só é colocada aqui, quando há IntersectionObserver e a pessoa NÃO pediu redução de movimento;
 *  - com "reduzir movimento" (inclusive ligado depois de a página abrir) tudo aparece na hora, sem deslocamento;
 *  - um observer por função, desligado quando não há mais o que observar e ao sair da página.
 */
(function landingMotion(win, doc) {
    const STAGGER_MS = 70;
    const MAX_STAGGER = 6;
    const REVEAL_GROUPS = [
        ['.hero__content > *', 'up'], ['.hero__visual', 'scale'], ['.access__header > *', 'up'], ['.access-card', 'up'],
        ['.section__title', 'up'], ['.section__text', 'up'], ['.timeline__step', 'up'], ['.features__item', 'up'],
        ['.site-footer__inner', 'up'],
    ];
    const PRESSABLE = '.btn-primary, .btn-secondary';
    const observers = [];
    const cleanups = [];
    const motionQuery = win.matchMedia ? win.matchMedia('(prefers-reduced-motion: reduce)') : null;
    const reduced = () => Boolean(motionQuery && motionQuery.matches);

    function revealTargets() {
        const targets = [];
        for (const [selector, kind] of REVEAL_GROUPS) {
            const siblingsSeen = new Map(); // atraso em sequência só entre irmãos (cards, passos, itens)
            doc.querySelectorAll(selector).forEach((el) => {
                const index = siblingsSeen.get(el.parentNode) ?? 0;
                siblingsSeen.set(el.parentNode, index + 1);
                el.setAttribute('data-reveal', kind);
                el.style.setProperty('--reveal-delay', `${Math.min(index, MAX_STAGGER) * STAGGER_MS}ms`);
                targets.push(el);
            });
        }
        return targets;
    }

    /** Entrada terminada: o elemento sai do controle do motion.js e volta a usar só as transições dele (hover). */
    function settle(el) {
        el.classList.add('is-visible');
        el.removeAttribute('data-reveal');
    }

    function setupReveal() {
        const targets = revealTargets();
        doc.documentElement.classList.add('motion-ready');
        let remaining = targets.length;
        const observer = new win.IntersectionObserver((entries) => {
            for (const entry of entries) {
                if (!entry.isIntersecting) continue;
                const el = entry.target;
                observer.unobserve(el);
                el.classList.add('is-visible');
                const onEnd = (event) => {
                    if (event.target !== el || event.propertyName !== 'transform') return;
                    el.removeEventListener('transitionend', onEnd);
                    settle(el);
                };
                el.addEventListener('transitionend', onEnd);
                remaining -= 1;
            }
            if (remaining <= 0) observer.disconnect();
        }, { threshold: 0.12, rootMargin: '0px 0px -6% 0px' });
        targets.forEach((el) => observer.observe(el));
        observers.push(observer);
        return targets;
    }

    /** Sombra no cabeçalho depois de rolar: uma sentinela no topo, sem ouvinte de scroll. */
    function setupHeaderShadow() {
        const header = doc.querySelector('.site-header');
        if (!header) return;
        const sentinel = doc.createElement('div');
        sentinel.setAttribute('aria-hidden', 'true');
        sentinel.style.cssText = 'position:absolute;top:0;left:0;width:1px;height:24px;pointer-events:none';
        doc.body.prepend(sentinel);
        const observer = new win.IntersectionObserver(([entry]) => {
            header.classList.toggle('site-header--scrolled', !entry.isIntersecting);
        });
        observer.observe(sentinel);
        observers.push(observer);
        cleanups.push(() => sentinel.remove());
    }

    /** Destaca no menu a seção que está no meio da tela. */
    function setupCurrentSection() {
        const links = new Map();
        doc.querySelectorAll('.site-header__nav a[href^="#"]').forEach((link) => {
            const section = doc.getElementById(link.getAttribute('href').slice(1));
            if (section) links.set(section, link);
        });
        if (links.size === 0) return;
        const observer = new win.IntersectionObserver((entries) => {
            for (const entry of entries) {
                if (!entry.isIntersecting) continue;
                links.forEach((link, section) => link.classList.toggle('is-current', section === entry.target));
            }
        }, { rootMargin: '-45% 0px -50% 0px' });
        links.forEach((_, section) => observer.observe(section));
        observers.push(observer);
    }

    /** Onda curta a partir do ponto tocado. Um único ouvinte delegado; a classe sai quando a animação acaba. */
    function setupPressFeedback() {
        const onPointerDown = (event) => {
            const el = event.target && event.target.closest ? event.target.closest(PRESSABLE) : null;
            if (!el || reduced()) return;
            const box = el.getBoundingClientRect();
            el.style.setProperty('--press-x', `${event.clientX - box.left}px`);
            el.style.setProperty('--press-y', `${event.clientY - box.top}px`);
            el.classList.remove('is-pressed');
            void el.offsetWidth; // reinicia a animação em toques seguidos
            el.classList.add('is-pressed');
        };
        const onAnimationEnd = (event) => {
            if (event.animationName === 'press-wave') event.target.classList.remove('is-pressed');
        };
        doc.addEventListener('pointerdown', onPointerDown, { passive: true });
        doc.addEventListener('animationend', onAnimationEnd);
        cleanups.push(() => {
            doc.removeEventListener('pointerdown', onPointerDown);
            doc.removeEventListener('animationend', onAnimationEnd);
        });
    }

    /** Brilho do card acompanha o ponteiro — só com mouse (em toque não há o que acompanhar). */
    function setupCardGlow() {
        if (!win.matchMedia || !win.matchMedia('(hover: hover) and (pointer: fine)').matches) return;
        doc.querySelectorAll('.access-card').forEach((card) => {
            const onMove = (event) => {
                const box = card.getBoundingClientRect();
                card.style.setProperty('--glow-x', `${event.clientX - box.left}px`);
                card.style.setProperty('--glow-y', `${event.clientY - box.top}px`);
            };
            card.addEventListener('pointermove', onMove, { passive: true });
            cleanups.push(() => card.removeEventListener('pointermove', onMove));
        });
    }

    function stopMotion() {
        observers.splice(0).forEach((observer) => observer.disconnect());
        doc.documentElement.classList.remove('motion-ready');
        doc.querySelectorAll('[data-reveal]').forEach(settle);
    }

    function start() {
        setupPressFeedback();
        if (reduced() || typeof win.IntersectionObserver !== 'function') return; // tudo visível, sem entradas
        setupReveal();
        setupHeaderShadow();
        setupCurrentSection();
        setupCardGlow();
        if (motionQuery && motionQuery.addEventListener) {
            const onChange = () => { if (reduced()) stopMotion(); };
            motionQuery.addEventListener('change', onChange);
            cleanups.push(() => motionQuery.removeEventListener('change', onChange));
        }
    }

    try {
        start();
    } catch (err) {
        // Falha de apresentação nunca pode esconder conteúdo.
        try { stopMotion(); } catch { /* nada a fazer */ }
    }
    // Saindo para o cache de voltar/avançar (bfcache, persisted = true), a página volta INTEIRA no botão Voltar,
    // com o mesmo DOM e os mesmos observers: não há o que limpar. Antes, os observers eram desligados aqui em
    // qualquer saída, e tudo o que ainda não tinha entrado (opacity 0 sob .motion-ready) ficava invisível para
    // sempre ao voltar: a Landing aparecia vazia até um F5.
    win.addEventListener('pagehide', (event) => {
        if (event && event.persisted) return;
        observers.splice(0).forEach((observer) => observer.disconnect());
        cleanups.splice(0).forEach((cleanup) => cleanup());
    });
    // Proteção adicional: se a página for restaurada sem observers ativos (navegador que os descarte), nada pode
    // continuar escondido à espera de uma entrada que não vai acontecer.
    win.addEventListener('pageshow', (event) => {
        if (event && event.persisted && observers.length === 0) {
            try { stopMotion(); } catch { /* nada a fazer */ }
        }
    });
}(window, document));
