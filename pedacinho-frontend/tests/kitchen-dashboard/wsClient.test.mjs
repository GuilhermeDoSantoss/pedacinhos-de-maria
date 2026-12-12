/**
 * K1 — wsClient.js REAL com WebSocket, timers e relógio falsos: aviso de queda, backoff, reassinatura sem
 * duplicidade e silêncio depois de disconnect().
 */
import test from 'node:test';
import assert from 'node:assert/strict';

const env = { sockets: [], timeouts: [], skew: 0 };

class FakeWebSocket {
    static OPEN = 1;

    constructor(url) {
        this.url = url;
        this.readyState = 1;
        this.sent = [];
        env.sockets.push(this);
    }

    send(frame) { this.sent.push(frame); }
    close() { this.readyState = 3; }
    open() { this.onopen?.(); }
    receive(frame) { this.onmessage?.({ data: frame }); }
    error() { this.onerror?.({ type: 'error' }); }
    drop() { this.readyState = 3; this.onclose?.(); }
    subscribes() { return this.sent.filter((frame) => frame.startsWith('SUBSCRIBE')); }
}

globalThis.WebSocket = FakeWebSocket;
globalThis.window = { location: { hostname: 'localhost' } };
globalThis.setTimeout = (fn, ms) => { env.timeouts.push({ fn, ms }); return env.timeouts.length; };
globalThis.clearTimeout = () => {}; // de propósito: o cliente não pode depender só do clearTimeout
const realNow = Date.now.bind(Date);
Date.now = () => realNow() + env.skew;

const { StompClient } = await import('../../kitchen-dashboard/js/modules/wsClient.js');

const CONNECTED = 'CONNECTED\nversion:1.2\n\n\0';
const message = (payload) => `MESSAGE\ndestination:/topic/kitchen-orders\nsubscription:sub-0\n\n${JSON.stringify(payload)}\0`;
const socket = () => env.sockets.at(-1);
const runTimer = () => env.timeouts.shift().fn();

function start() {
    env.sockets.length = 0; env.timeouts.length = 0;
    const calls = { ready: 0, errors: 0, disconnects: [], messages: [] };
    const client = new StompClient('ws://localhost:8080/ws');
    client.connect(() => { calls.ready += 1; }, () => { calls.errors += 1; }, () => ({ Authorization: 'Bearer jwt-test' }),
        (info) => calls.disconnects.push(info));
    client.subscribe('/topic/kitchen-orders', (payload) => calls.messages.push(payload));
    return { client, calls };
}

test('conexão inicial: envia CONNECT autenticado, assina uma vez e não avisa queda', () => {
    const { calls } = start();
    socket().open();
    socket().receive(CONNECTED);

    assert.match(socket().sent[0], /^CONNECT\n[\s\S]*Authorization:Bearer jwt-test/);
    assert.equal(socket().subscribes().length, 1);
    assert.equal(calls.ready, 1);
    assert.deepEqual(calls.disconnects, []);
    assert.equal(env.timeouts.length, 0);
});

test('fechamento inesperado: avisa a queda uma vez, informa a espera e agenda uma única reconexão', () => {
    const { calls } = start();
    socket().open();
    socket().receive(CONNECTED);
    env.skew += 60_000; // conexão ficou estável
    socket().drop();

    assert.equal(calls.disconnects.length, 1);
    assert.equal(calls.disconnects[0].retryInMs, 1000);
    assert.equal(env.timeouts.length, 1);
    assert.equal(env.timeouts[0].ms, 1000);
});

test('conexão inicial indisponível: erro de transporte e fechamento são avisados; a espera cresce até 30 s', () => {
    const { calls } = start();
    const delays = [];
    for (let i = 0; i < 8; i += 1) {
        socket().error();
        socket().drop();
        assert.equal(env.timeouts.length, 1, 'nunca mais de uma reconexão pendente');
        delays.push(env.timeouts[0].ms);
        runTimer();
    }

    assert.deepEqual(delays, [1000, 2000, 4000, 8000, 16000, 30000, 30000, 30000]);
    assert.equal(calls.errors, 8);
    assert.equal(calls.disconnects.length, 8);
    assert.equal(calls.ready, 0);
    assert.equal(env.sockets.length, 9, 'uma tentativa por espera, sem avalanche');
});

test('conexão que cai logo depois de conectar não volta a tentar a cada 1 s; a estável volta', () => {
    start();
    const delays = [];
    for (let i = 0; i < 4; i += 1) {
        socket().open();
        socket().receive(CONNECTED);
        socket().drop(); // ex.: assinatura recusada pelo servidor logo após o CONNECTED
        delays.push(env.timeouts[0].ms);
        runTimer();
    }
    assert.deepEqual(delays, [1000, 2000, 4000, 8000]);

    socket().open();
    socket().receive(CONNECTED);
    env.skew += 5_000;
    socket().drop();
    assert.equal(env.timeouts[0].ms, 1000, 'depois de uma conexão estável a espera recomeça');
});

test('reconexões seguidas: cada socket recebe exatamente uma assinatura por tópico e as mensagens chegam uma vez', () => {
    const { calls } = start();
    for (let i = 0; i < 3; i += 1) {
        socket().open();
        socket().receive(CONNECTED);
        assert.equal(socket().subscribes().length, 1);
        socket().receive(message({ n: i }));
        socket().drop();
        runTimer();
    }
    socket().open();
    socket().receive(CONNECTED);

    assert.equal(socket().subscribes().length, 1);
    assert.deepEqual(calls.messages, [{ n: 0 }, { n: 1 }, { n: 2 }]);
    assert.equal(calls.ready, 4);
});

test('disconnect(): a reconexão pendente não abre outro socket e o socket antigo não entrega mais nada', () => {
    const { client, calls } = start();
    socket().open();
    socket().receive(CONNECTED);
    socket().drop();
    const old = socket();
    assert.equal(env.timeouts.length, 1);

    client.disconnect();
    runTimer();
    assert.equal(env.sockets.length, 1, 'nenhum socket novo depois de disconnect()');

    old.open();
    old.receive(CONNECTED);
    old.receive(message({ late: true }));
    old.error();
    old.drop();
    assert.equal(calls.ready, 1);
    assert.deepEqual(calls.messages, []);
    assert.equal(calls.errors, 0);
    assert.equal(calls.disconnects.length, 1);
    assert.equal(env.timeouts.length, 0);
});

test('socket substituído: eventos atrasados do socket anterior são ignorados', () => {
    const { calls } = start();
    const first = socket();
    first.open();
    first.receive(CONNECTED);
    first.drop();
    runTimer();
    const second = socket();
    second.open();
    second.receive(CONNECTED);

    first.receive(message({ stale: true }));
    first.drop();

    assert.deepEqual(calls.messages, []);
    assert.equal(calls.disconnects.length, 1);
    assert.equal(env.timeouts.length, 0, 'o socket antigo não agenda reconexão');
    assert.notEqual(first, second);
});

test('sem onDisconnect (uso antigo): continua reconectando normalmente', () => {
    env.sockets.length = 0; env.timeouts.length = 0;
    const client = new StompClient('ws://localhost:8080/ws');
    let ready = 0;
    client.connect(() => { ready += 1; });
    socket().open();
    socket().receive(CONNECTED);
    socket().drop();
    runTimer();
    socket().open();
    socket().receive(CONNECTED);
    assert.equal(ready, 2);
});
