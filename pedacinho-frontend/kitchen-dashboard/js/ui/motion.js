/**
 * V1 — movimento e microinterações da Kitchen. SÓ apresentação.
 *
 * Este módulo não importa nem altera dashboard.js, columnManager.js, wsClient.js, ordersApi.js ou a autenticação
 * (K1–K4): ele OBSERVA o quadro que esses módulos produzem e acrescenta classes de animação e o contador de cada
 * coluna. Não faz rede, não lê token, não muda estado de pedido. Se não carregar, o painel funciona igual.
 *
 * Regras da cozinha: cada animação acontece uma vez e a classe é removida ao terminar (nada pisca em laço);
 * nenhuma animação muda tamanho ou posição de botão; com "reduzir movimento" nenhuma classe é aplicada (o contador
 * continua, é informação). Observers e ouvintes são desligados ao sair da página.
 */
const PRESSABLE = '.btn, .ticket__action, .ticket__optout-button, .ticket__contact';
const ONE_SHOT = {
    'press-wave': ['is-pressed'], 'ticket-enter': ['is-entering'], 'ticket-new': ['is-new'], 'ticket-moved': ['is-moved'],
    'count-bump': ['is-bumped'], 'action-sent': ['is-sent'], 'view-enter': ['is-entering-view'], 'notice-enter': ['is-entering'],
    'synced-sweep': ['board--synced'],
};
const VIEWS = ['#auth-gate', '#shift-gate', '#board'];
const BULK = 3; // a partir de tantos tickets de uma vez é carga da lista, não pedido novo
const MAX_STAGGER = 8;

export function initMotion(doc = document, win = window) {
    const observers = [];
    const cleanups = [];
    const motionQuery = win.matchMedia ? win.matchMedia('(prefers-reduced-motion: reduce)') : null;
    const reduced = () => Boolean(motionQuery && motionQuery.matches);
    const closest = (target, selector) => (target && target.closest ? target.closest(selector) : null);
    const isTicket = (node) => Boolean(node && node.classList && node.classList.contains('ticket'));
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
        const classes = ONE_SHOT[event.animationName];
        if (!classes || !event.target.classList) return;
        // o cabeçalho anima em nome do quadro (#board é quem carrega a classe)
        const owner = event.animationName === 'synced-sweep' ? closest(event.target, '#board') : event.target;
        if (owner) owner.classList.remove(...classes);
    });

    listen(doc, 'pointerdown', (event) => {
        const el = closest(event.target, PRESSABLE);
        if (!el || el.disabled || reduced()) return;
        const box = el.getBoundingClientRect();
        el.style.setProperty('--press-x', `${event.clientX - box.left}px`);
        el.style.setProperty('--press-y', `${event.clientY - box.top}px`);
        play(el, 'is-pressed');
    }, { passive: true });

    // Clique no botão de avançar o pedido: confirmação imediata de que o toque foi registrado.
    listen(doc, 'click', (event) => play(closest(event.target, '.ticket__action'), 'is-sent'));

    // ---- Quadro: contador por coluna, entrada de tickets, pedido novo e mudança de coluna ----
    const columns = Array.from(doc.querySelectorAll('.column')).map((column) => {
        const list = column.querySelector('.column__list');
        const title = column.querySelector('.column__title');
        if (!list || !title) return null;
        const count = doc.createElement('span');
        count.className = 'column__count';
        count.textContent = '0';
        count.setAttribute('aria-label', '0 pedidos');
        title.append(count);
        cleanups.push(() => count.remove());
        return { id: column.id, list, count, shown: 0 };
    }).filter(Boolean);

    const whereIs = new Map(); // código do pedido -> coluna em que foi visto por último (só para escolher a animação)
    const ticketsIn = (column) => Array.from(column.list.children ?? []).filter(isTicket);

    function refreshCounts() {
        for (const column of columns) {
            const total = ticketsIn(column).length;
            if (total === column.shown) continue;
            column.shown = total;
            column.count.textContent = String(total);
            column.count.setAttribute('aria-label', total === 1 ? '1 pedido' : `${total} pedidos`);
            play(column.count, 'is-bumped');
        }
    }

    function onBoardChange(records) {
        const added = [];
        for (const record of records) {
            const column = columns.find((c) => c.list === record.target);
            if (!column) continue;
            for (const node of record.addedNodes ?? []) {
                if (isTicket(node) && node.isConnected !== false) added.push({ node, column });
            }
        }
        const bulk = added.length >= BULK;
        added.forEach(({ node, column }, index) => {
            const code = node.dataset ? node.dataset.orderCode : undefined;
            const before = code ? whereIs.get(code) : undefined;
            if (code) whereIs.set(code, column.id);
            if (before === column.id) return; // o mesmo pedido recriado no mesmo lugar (ressincronização): nada a anunciar
            if (before) {
                play(node, 'is-moved');
            } else if (bulk) {
                node.style.setProperty('--enter-index', String(Math.min(index, MAX_STAGGER)));
                play(node, 'is-entering');
            } else {
                play(node, 'is-new');
            }
        });
        // pedidos que saíram do quadro deixam de ser lembrados
        const present = new Set(columns.flatMap((column) => ticketsIn(column).map((t) => (t.dataset ? t.dataset.orderCode : undefined))));
        for (const code of [...whereIs.keys()]) if (!present.has(code)) whereIs.delete(code);
        refreshCounts();
    }
    if (typeof win.MutationObserver === 'function' && columns.length > 0) {
        const observer = new win.MutationObserver(onBoardChange);
        columns.forEach((column) => observer.observe(column.list, { childList: true }));
        observers.push(observer);
    }

    // ---- Aviso do quadro: entra suave; quando some (conexão de volta e pedidos recarregados), uma faixa passa ----
    const notice = doc.querySelector('#board-error');
    const board = doc.querySelector('#board');
    let noticeShown = notice ? !notice.classList.contains('hidden') : false;
    observe(notice, { attributes: true, attributeFilter: ['class'] }, () => {
        const shown = !notice.classList.contains('hidden');
        if (shown === noticeShown) return;
        noticeShown = shown;
        if (shown) play(notice, 'is-entering');
        else play(board, 'board--synced');
    });

    // ---- Troca de tela (acesso → início de turno → quadro): a tela que aparece entra suave ----
    for (const selector of VIEWS) {
        const view = doc.querySelector(selector);
        if (!view) continue;
        let shown = !view.classList.contains('hidden');
        observe(view, { attributes: true, attributeFilter: ['class'] }, () => {
            const now = !view.classList.contains('hidden');
            if (now === shown) return;
            shown = now;
            if (now) play(view, 'is-entering-view');
        });
    }

    const stop = () => {
        observers.splice(0).forEach((observer) => observer.disconnect());
        cleanups.splice(0).forEach((cleanup) => cleanup());
        whereIs.clear();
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
        // Falha de apresentação nunca pode atrapalhar a operação da cozinha.
    }
}
