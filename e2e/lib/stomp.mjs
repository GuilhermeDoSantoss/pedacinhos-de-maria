/**
 * Cliente STOMP 1.2 mínimo sobre o WebSocket nativo do Node 22, para observar o que o backend publica em
 * /topic/kitchen-orders e /topic/order-status/{codigo} pelo endpoint real /ws.
 */
export class StompClient {
    constructor(url) {
        this.url = url;
        this.frames = [];
        this.messages = [];
        this.closed = false;
        this.waiters = [];
    }

    connect(headers = {}) {
        return new Promise((resolve, reject) => {
            const ws = new WebSocket(this.url);
            this.ws = ws;
            const timer = setTimeout(() => reject(new Error('STOMP: CONNECTED não chegou')), 10_000);
            ws.onopen = () => this.#send('CONNECT', { 'accept-version': '1.2', 'heart-beat': '0,0', ...headers });
            ws.onclose = () => {
                this.closed = true;
                clearTimeout(timer);
                reject(new Error('STOMP: conexão fechada'));
                this.#notify();
            };
            ws.onerror = () => {};
            ws.onmessage = (event) => {
                const frame = parseFrame(String(event.data));
                if (!frame) return;
                this.frames.push(frame);
                if (frame.command === 'CONNECTED') {
                    clearTimeout(timer);
                    resolve(this);
                } else if (frame.command === 'ERROR') {
                    clearTimeout(timer);
                    reject(new Error(`STOMP ERROR: ${frame.headers.message ?? ''}`));
                } else if (frame.command === 'MESSAGE') {
                    let body = frame.body;
                    try { body = JSON.parse(frame.body); } catch { /* texto */ }
                    this.messages.push({ destination: frame.headers.destination, body });
                }
                this.#notify();
            };
        });
    }

    subscribe(destination) {
        this.#send('SUBSCRIBE', { id: `sub-${this.frames.length}-${destination}`, destination });
    }

    messagesTo(destination) {
        return this.messages.filter((m) => m.destination === destination);
    }

    /** Espera até `predicate()` ser verdadeiro (ou falha após timeoutMs). */
    async waitFor(predicate, timeoutMs = 15_000, label = 'condição STOMP') {
        const deadline = Date.now() + timeoutMs;
        while (!predicate()) {
            if (Date.now() > deadline) throw new Error(`tempo esgotado esperando ${label}`);
            await new Promise((resolve) => {
                this.waiters.push(resolve);
                setTimeout(resolve, 200);
            });
        }
    }

    close() {
        try { this.ws?.close(); } catch { /* já fechado */ }
    }

    #notify() {
        const waiters = this.waiters;
        this.waiters = [];
        waiters.forEach((w) => w());
    }

    #send(command, headers, body = '') {
        const lines = [command, ...Object.entries(headers).map(([k, v]) => `${k}:${v}`), '', body];
        this.ws.send(`${lines.join('\n')}\0`);
    }
}

function parseFrame(raw) {
    const text = raw.replace(/\0$/, '');
    if (!text.trim()) return null; // heart-beat
    const [head, ...rest] = text.split('\n\n');
    const [command, ...headerLines] = head.split('\n');
    const headers = Object.fromEntries(headerLines.map((l) => {
        const i = l.indexOf(':');
        return [l.slice(0, i), l.slice(i + 1)];
    }));
    return { command: command.trim(), headers, body: rest.join('\n\n') };
}
