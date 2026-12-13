/**
 * DOM mínimo, só o que o Admin usa (ids fixos do index.html, abas de filtro, createElement, classList, eventos),
 * para testar os módulos reais com `node --test`, sem jsdom nem qualquer dependência.
 */
export class FakeNode {}

class FakeText extends FakeNode {
    constructor(text) { super(); this.text = String(text); }
    get textContent() { return this.text; }
}

export class FakeElement extends FakeNode {
    constructor(tag) {
        super();
        this.tagName = tag.toUpperCase();
        this.children = [];
        this.attributes = {};
        this.dataset = {};
        this.style = {};
        this.listeners = {};
        this.className = '';
        this.disabled = false;
        this.value = '';
    }

    get classList() {
        const element = this;
        const names = () => element.className.split(/\s+/).filter(Boolean);
        const api = {
            add(name) { if (!names().includes(name)) element.className = [...names(), name].join(' '); },
            remove(name) { element.className = names().filter((n) => n !== name).join(' '); },
            contains(name) { return names().includes(name); },
            toggle(name, force) { (force ?? !api.contains(name)) ? api.add(name) : api.remove(name); },
        };
        return api;
    }

    setAttribute(name, value) { this.attributes[name] = String(value); }
    addEventListener(type, handler, options = {}) { (this.listeners[type] ||= []).push({ handler, once: options.once === true }); }
    listenerCount(type) { return (this.listeners[type] ?? []).length; }

    /** Dispara o evento como o navegador: todos os ouvintes registrados, respeitando `once`. Devolve o evento. */
    dispatch(type) {
        const event = { type, currentTarget: this, target: this, defaultPrevented: false, preventDefault() { this.defaultPrevented = true; } };
        const current = [...(this.listeners[type] ?? [])];
        this.listeners[type] = (this.listeners[type] ?? []).filter((l) => !l.once);
        for (const { handler } of current) handler(event);
        return event;
    }

    /** Clique de verdade: um botão desabilitado não dispara nada. */
    click() { return this.disabled ? null : this.dispatch('click'); }

    append(...nodes) { for (const node of nodes) this.children.push(node instanceof FakeNode ? node : new FakeText(node)); }
    appendChild(node) { this.append(node); return node; }
    prepend(node) { this.children.unshift(node); }

    set innerHTML(value) { if (value === '') this.children = []; }
    get innerHTML() { return ''; }
    get textContent() { return this.children.map((child) => child.textContent).join(''); }
    set textContent(value) { this.children = [new FakeText(value)]; }

    descendants() {
        return this.children.flatMap((child) => (child instanceof FakeElement ? [child, ...child.descendants()] : []));
    }
    byClass(name) { return this.descendants().filter((el) => el.classList.contains(name)); }
}

const FIXED = {
    '#login-gate': 'div', '#login-form': 'form', '#login-email': 'input', '#login-password': 'input',
    '#login-error': 'p', '#login-submit': 'button', '#panel': 'div', '#logout-button': 'button',
    '#panel-error': 'p', '#users-list': 'div', '#empty-message': 'p',
};

export const LOGIN_CONTROLS = ['#login-email', '#login-password', '#login-submit'];

/** Página nova, no estado em que o index.html chega ao navegador. */
export function installFakeDom() {
    const fixed = Object.fromEntries(Object.entries(FIXED).map(([selector, tag]) => [selector, new FakeElement(tag)]));
    for (const selector of ['#panel', '#login-error', '#panel-error', '#empty-message']) fixed[selector].classList.add('hidden');
    fixed['#login-submit'].textContent = 'Entrar';
    // Como no index.html: os campos e o botão de login chegam desabilitados; só o adminGate.js os habilita.
    for (const selector of LOGIN_CONTROLS) fixed[selector].disabled = true;
    const tabs = ['', 'PENDING', 'APPROVED', 'REJECTED'].map((status, index) => {
        const tab = new FakeElement('button');
        tab.className = index === 0 ? 'filter-tab filter-tab--active' : 'filter-tab';
        tab.dataset.status = status;
        return tab;
    });
    const documentListeners = {};
    const body = new FakeElement('body');
    globalThis.Node = FakeNode;
    globalThis.document = {
        body,
        querySelector: (selector) => fixed[selector] ?? null,
        querySelectorAll: (selector) => (selector === '.filter-tab' ? tabs : []),
        createElement: (tag) => new FakeElement(tag),
        createTextNode: (text) => new FakeText(text),
        addEventListener: (type, handler) => { documentListeners[type] = handler; },
    };
    return { fixed, tabs, body, ready: () => documentListeners.DOMContentLoaded() };
}

let nextId = 0;
export function makeUser(overrides = {}) {
    nextId += 1;
    return { id: `user-${nextId}`, name: `Funcionário Fictício ${nextId}`, email: `funcionario${nextId}@exemplo.test`,
        role: 'KITCHEN', status: 'PENDING', createdAt: '2026-12-01T12:00:00Z', ...overrides };
}
