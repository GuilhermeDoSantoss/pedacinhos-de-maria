/**
 * DOM mínimo, só o que o Kitchen Dashboard usa (createElement, classList, dataset, querySelector por
 * [data-role]), para testar os módulos reais com `node --test`, sem jsdom nem qualquer dependência.
 */
export class FakeNode {}

export class FakeText extends FakeNode {
    constructor(text) {
        super();
        this.text = String(text);
        this.parent = null;
    }

    get textContent() {
        return this.text;
    }
}

export class FakeElement extends FakeNode {
    constructor(tag) {
        super();
        this.tagName = tag.toUpperCase();
        this.children = [];
        this.attributes = {};
        this.dataset = {};
        this.handlers = {};
        this.parent = null;
        this.className = '';
        this.disabled = false;
    }

    get classList() {
        const element = this;
        const names = () => element.className.split(/\s+/).filter(Boolean);
        return {
            add(name) { if (!names().includes(name)) element.className = [...names(), name].join(' '); },
            remove(name) { element.className = names().filter((n) => n !== name).join(' '); },
            contains(name) { return names().includes(name); },
        };
    }

    setAttribute(name, value) { this.attributes[name] = String(value); }
    getAttribute(name) { return this.attributes[name] ?? null; }
    addEventListener(type, handler) { (this.handlers[type] ||= []).push(handler); }

    /** Dispara os handlers de click, como o navegador faria (sem respeitar `disabled`; o teste decide). */
    click() {
        for (const handler of this.handlers.click ?? []) handler({});
    }

    append(...nodes) {
        for (const node of nodes) {
            node.parent = this;
            this.children.push(node);
        }
    }

    appendChild(node) { this.append(node); return node; }

    prepend(node) {
        node.parent = this;
        this.children.unshift(node);
    }

    remove() {
        if (!this.parent) return;
        this.parent.children = this.parent.children.filter((child) => child !== this);
        this.parent = null;
    }

    /** O código real limpa as colunas com `innerHTML = ''`. */
    set innerHTML(value) {
        this.children = [];
    }

    get innerHTML() { return ''; }

    get textContent() { return this.children.map((child) => child.textContent).join(''); }

    set textContent(value) {
        this.children = [];
        if (value !== '') this.append(new FakeText(value));
    }

    /** Suporta [data-role="x"] e .classe, procurando em todos os descendentes. */
    querySelector(selector) {
        const role = selector.match(/^\[data-role="(.+)"\]$/)?.[1];
        const className = selector.match(/^\.(.+)$/)?.[1];
        const stack = [...this.children];
        while (stack.length) {
            const node = stack.shift();
            if (!(node instanceof FakeElement)) continue;
            if ((role && node.dataset.role === role) || (className && node.classList.contains(className))) return node;
            stack.unshift(...node.children);
        }
        return null;
    }

    descendants() {
        const found = [];
        const stack = [...this.children];
        while (stack.length) {
            const node = stack.shift();
            if (node instanceof FakeElement) {
                found.push(node);
                stack.unshift(...node.children);
            }
        }
        return found;
    }
}

const COLUMN_SELECTORS = {
    RECEIVED: '#column-waiting .column__list',
    PREPARING: '#column-preparing .column__list',
    READY: '#column-ready .column__list',
    DELIVERED: '#column-delivered .column__list',
};

/** Instala document/Node globais e devolve as listas das colunas e os elementos fixos da página. */
export function installFakeDom() {
    const columns = Object.fromEntries(Object.entries(COLUMN_SELECTORS).map(([status]) => [status, new FakeElement('div')]));
    const fixed = {};
    for (const id of ['#auth-gate', '#shift-gate', '#board', '#start-shift-button', '#logout-button', '#board-error']) {
        fixed[id] = new FakeElement(id === '#start-shift-button' || id === '#logout-button' ? 'button' : 'div');
    }
    fixed['#board-error'].className = 'board-error hidden';
    const documentHandlers = {};

    globalThis.Node = FakeNode;
    globalThis.document = {
        querySelector(selector) {
            const status = Object.keys(COLUMN_SELECTORS).find((key) => COLUMN_SELECTORS[key] === selector);
            return status ? columns[status] : (fixed[selector] ?? null);
        },
        createElement: (tag) => new FakeElement(tag),
        createTextNode: (text) => new FakeText(text),
        addEventListener(type, handler) { documentHandlers[type] = handler; },
    };
    return { columns, fixed, documentHandlers };
}

export function ticketsIn(list) {
    return list.children.filter((child) => child instanceof FakeElement);
}

export function allTickets(columns) {
    return Object.values(columns).flatMap(ticketsIn);
}

export function findTicket(columns, orderCode) {
    return allTickets(columns).find((ticket) => ticket.dataset.orderCode === orderCode) ?? null;
}

export function columnOf(columns, orderCode) {
    return Object.keys(columns).find((status) => ticketsIn(columns[status]).some((t) => t.dataset.orderCode === orderCode)) ?? null;
}

export function makeOrder(overrides = {}) {
    return {
        orderCode: 'PM-AAAA0001',
        customerName: 'Maria',
        mealName: 'Feijoada',
        sideDishName: 'Arroz',
        extras: [],
        drinks: [],
        totalPrice: 28.9,
        pickupTime: '12:30',
        orderType: 'TAKEAWAY',
        needsDisposableCutlery: true,
        paymentMethod: 'PIX',
        observation: null,
        phoneNumber: '21999998888',
        status: 'RECEIVED',
        timerState: 'GREEN',
        createdAt: new Date().toISOString(),
        ...overrides,
    };
}
