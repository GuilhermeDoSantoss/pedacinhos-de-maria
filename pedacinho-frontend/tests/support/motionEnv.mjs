/**
 * Navegador mínimo para testar os módulos de movimento (V1) sem jsdom: elementos com classList, style, atributos,
 * ouvintes e uma árvore simples; IntersectionObserver, MutationObserver e matchMedia controlados pelo teste.
 */
export class El {
    constructor(tag = 'div', { classes = [], attrs = {}, parent = null, text = '' } = {}) {
        this.tagName = tag.toUpperCase();
        this.nodeType = 1;
        this.attrs = { ...attrs };
        this.children = [];
        this.parentNode = null;
        this.listeners = {};
        this.props = {};
        this.textContent = text;
        this.isConnected = true;
        this.disabled = false;
        this.dataset = {};
        const set = new Set(classes);
        this.classList = {
            add: (...names) => names.forEach((n) => set.add(n)),
            remove: (...names) => names.forEach((n) => set.delete(n)),
            contains: (n) => set.has(n),
            toggle: (n, force) => { const on = force ?? !set.has(n); if (on) set.add(n); else set.delete(n); return on; },
            get list() { return [...set]; },
        };
        this.style = { cssText: '', setProperty: (k, v) => { this.props[k] = v; }, removeProperty: (k) => { delete this.props[k]; } };
        if (parent) parent.append(this);
    }
    get offsetWidth() { return 100; }
    get id() { return this.attrs.id ?? ''; }
    get className() { return this.classList.list.join(' '); }
    set className(value) { this.classList.remove(...this.classList.list); this.classList.add(...String(value).split(/\s+/).filter(Boolean)); }
    setAttribute(k, v) { this.attrs[k] = String(v); }
    getAttribute(k) { return this.attrs[k] ?? null; }
    hasAttribute(k) { return k in this.attrs; }
    removeAttribute(k) { delete this.attrs[k]; }
    append(...nodes) { for (const n of nodes) { n.parentNode = this; n.isConnected = this.isConnected; this.children.push(n); } }
    prepend(node) { node.parentNode = this; node.isConnected = this.isConnected; this.children.unshift(node); }
    remove() { if (this.parentNode) this.parentNode.children = this.parentNode.children.filter((c) => c !== this); this.parentNode = null; this.isConnected = false; }
    addEventListener(type, fn) { (this.listeners[type] ??= []).push(fn); }
    removeEventListener(type, fn) { this.listeners[type] = (this.listeners[type] ?? []).filter((f) => f !== fn); }
    dispatch(type, event = {}) { for (const fn of [...(this.listeners[type] ?? [])]) fn({ type, target: this, ...event }); }
    count(type) { return (this.listeners[type] ?? []).length; }
    getBoundingClientRect() { return { left: 10, top: 20, width: 100, height: 40 }; }
    matches(selector) { return selector.split(',').some((part) => matchesSimple(this, part.trim())); }
    closest(selector) { let el = this; while (el && el.matches) { if (el.matches(selector)) return el; el = el.parentNode; } return null; }
    get descendants() { return this.children.flatMap((c) => [c, ...c.descendants]); }
    querySelectorAll(selector) { return this.descendants.filter((el) => el.matches(selector)); }
    querySelector(selector) { return this.querySelectorAll(selector)[0] ?? null; }
    contains(node) { return node === this || this.descendants.includes(node); }
}

/** Seletores usados pelos módulos: tag, .classe, #id, [attr], [attr="v"], [attr^="v"], combinações e "pai > *". */
function matchesSimple(el, selector) {
    const child = selector.match(/^(.+?)\s*>\s*\*$/);
    if (child) return Boolean(el.parentNode?.matches) && matchesSimple(el.parentNode, child[1]);
    const parts = selector.split(/\s+/);
    if (parts.length > 1) {
        if (!matchesSimple(el, parts.at(-1))) return false;
        const ancestor = parts.slice(0, -1).join(' ');
        for (let p = el.parentNode; p && p.matches; p = p.parentNode) if (matchesSimple(p, ancestor)) return true;
        return false;
    }
    const tokens = selector.match(/(\[[^\]]+\]|[.#]?[\w-]+)/g) ?? [];
    return tokens.every((token) => {
        if (token.startsWith('.')) return el.classList.contains(token.slice(1));
        if (token.startsWith('#')) return el.attrs.id === token.slice(1);
        if (token.startsWith('[')) {
            const m = token.match(/^\[([\w-]+)(?:(\^?=)"?([^"\]]*)"?)?\]$/);
            if (!m) return false;
            const value = el.getAttribute(m[1]);
            if (m[2] === undefined) return value !== null;
            return m[2] === '=' ? value === m[3] : (value ?? '').startsWith(m[3]);
        }
        return el.tagName === token.toUpperCase();
    });
}

export function makeEnv({ reducedMotion = false, intersectionObserver = true, mutationObserver = true, finePointer = true } = {}) {
    const html = new El('html');
    const body = new El('body', { parent: html });
    const ios = []; const mos = []; const timers = []; let timerId = 0;
    const media = { matches: reducedMotion, listeners: [], addEventListener(_, fn) { this.listeners.push(fn); }, removeEventListener(_, fn) { this.listeners = this.listeners.filter((f) => f !== fn); } };
    const doc = new El('#document');
    doc.documentElement = html; doc.body = body; doc.children = [html]; html.parentNode = doc;
    doc.createElement = (tag) => new El(tag);
    doc.getElementById = (id) => doc.querySelector(`#${id}`);
    const win = new El('#window');
    win.document = doc;
    win.matchMedia = (query) => (query.includes('reduced-motion') ? media : { matches: finePointer, addEventListener() {}, removeEventListener() {} });
    win.setTimeout = (fn, ms) => { const id = ++timerId; timers.push({ id, fn, ms }); return id; };
    win.clearTimeout = (id) => { const i = timers.findIndex((t) => t.id === id); if (i >= 0) timers.splice(i, 1); };
    win.requestAnimationFrame = (fn) => { fn(0); return 0; };
    if (intersectionObserver) {
        win.IntersectionObserver = class {
            constructor(callback, options) { this.callback = callback; this.options = options; this.observed = new Set(); this.disconnected = false; ios.push(this); }
            observe(el) { this.observed.add(el); }
            unobserve(el) { this.observed.delete(el); }
            disconnect() { this.disconnected = true; this.observed.clear(); }
            enter(...els) { this.callback(els.map((target) => ({ target, isIntersecting: true })), this); }
            leave(...els) { this.callback(els.map((target) => ({ target, isIntersecting: false })), this); }
        };
    }
    if (mutationObserver) {
        win.MutationObserver = class {
            constructor(callback) { this.callback = callback; this.targets = []; this.disconnected = false; mos.push(this); }
            observe(target, options) { this.targets.push({ target, options }); }
            disconnect() { this.disconnected = true; this.targets = []; }
            notify(records) { if (!this.disconnected) this.callback(records, this); }
        };
    }
    return {
        win, doc, html, body, ios, mos, timers, media,
        setReducedMotion(value) { media.matches = value; media.listeners.forEach((fn) => fn({ matches: value })); },
        runTimers() { for (const t of timers.splice(0)) t.fn(); },
        install() { globalThis.window = win; globalThis.document = doc; },
    };
}
