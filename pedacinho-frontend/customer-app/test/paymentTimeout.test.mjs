// Tempo limite e recuperação do pagamento PIX: a tela nunca fica carregando para sempre, e uma resposta que não
// chegou nunca vira nova cobrança automática. Timers controlados e fetch simulado; nenhum serviço real.
import test, { mock, beforeEach, afterEach } from 'node:test';
import assert from 'node:assert/strict';
import { JSDOM } from 'jsdom';

const dom = new JSDOM('<!doctype html><body></body>', { url: 'http://localhost/' });
const visited = [];
const fakeLocation = { assign: (url) => visited.push(url), search: '', pathname: '/', hostname: 'localhost' };
globalThis.window = new Proxy(dom.window, {
    get(target, prop) {
        if (prop === 'location') return fakeLocation;
        const value = target[prop];
        return typeof value === 'function' ? value.bind(target) : value;
    },
});
globalThis.document = dom.window.document;
globalThis.Node = dom.window.Node;
globalThis.CustomEvent = dom.window.CustomEvent;
globalThis.localStorage = dom.window.localStorage;
dom.window.scrollTo = () => {};

const { startPixPayment, resumePixPayment } = await import('../js/components/pixPayment.js');
const { loadPendingCheckout } = await import('../js/utils/pendingCheckout.js');
const { createPayment, fetchPayment, RequestTimeoutError, ApiRequestError } = await import('../js/api/orderApi.js');

const START = Date.parse('2026-11-05T12:00:00Z');
const CREATE_TIMEOUT_MS = 30_000;
const FETCH_TIMEOUT_MS = 20_000;
// Código fictício no formato do BR Code (começa com 000201); não é pagável.
const PIX_CODE = '00020101021226950014br.gov.bcb.pix2573api.openpix.com.br/api/testaccount/qr/v1/FICTICIO0000000000000000000000005204000053039865406028.905802BR5914PEDACINHO_TEST6009Sao_Paulo6304ABCD';
const order = { orderCode: 'AB12CD', customerName: 'Maria Ficticia' };
const payment = (over = {}) => ({
    paymentId: 'p1', orderCode: 'AB12CD', amount: 28.9, status: 'PENDING', qrCode: null, copyPaste: PIX_CODE,
    checkoutUrl: 'https://www.mercadopago.com.br/checkout/v1/redirect?pref_id=ficticio', reviewRequired: false,
    createdAt: new Date(Date.now()).toISOString(), expiresAt: new Date(Date.now() + 300_000).toISOString(), ...over,
});
const NOT_FOUND = [404, { status: 404, message: 'Pagamento não encontrado' }];
const never = () => new Promise(() => {});
/** Resposta que o teste libera quando quiser, para simular o servidor respondendo tarde. */
const deferred = () => { let release; const promise = new Promise((r) => { release = r; }); return { promise, release }; };

const flush = async () => { for (let i = 0; i < 6; i += 1) await new Promise((r) => setImmediate(r)); };
const tick = async (ms) => {
    for (let elapsed = 0; elapsed < ms; elapsed += 500) {
        mock.timers.tick(Math.min(500, ms - elapsed));
        await flush();
    }
};

let calls;
let signals;
let routes;
const POST = 'POST /orders/AB12CD/payment';
const GET = 'GET /orders/AB12CD/payment';
const count = (key) => calls.filter((c) => c === key).length;
const sequence = (...items) => () => { const next = items.length > 1 ? items.shift() : items[0]; return typeof next === 'function' ? next() : next; };

let root;
let logged;
const consoleBackup = {};
const paid = () => { paid.count += 1; };
beforeEach(() => {
    mock.timers.enable({ apis: ['setTimeout', 'setInterval', 'Date'], now: START });
    localStorage.clear();
    visited.length = 0;
    paid.count = 0;
    document.body.innerHTML = '<section id="step-pix" class="step"></section>';
    root = document.getElementById('step-pix');
    calls = [];
    signals = [];
    routes = {};
    globalThis.fetch = async (url, options = {}) => {
        const key = `${options.method ?? 'GET'} ${new URL(url).pathname.replace('/api/v1', '')}`;
        calls.push(key);
        signals.push(options.signal);
        const handler = routes[key];
        if (!handler) throw new Error(`rota não prevista: ${key}`);
        const out = await (typeof handler === 'function' ? handler() : handler);
        if (out instanceof Error) throw out;
        const [status, body] = out;
        return { ok: status < 300, status, json: async () => body };
    };
    logged = [];
    for (const level of ['log', 'info', 'warn', 'error']) {
        consoleBackup[level] = console[level];
        console[level] = (...args) => logged.push(args.map(String).join(' '));
    }
});
afterEach(async () => {
    // Encerra a tela do teste com os timers simulados ainda ativos. Sem isso o módulo guardaria ids de timers
    // de um relógio simulado já descartado, e cancelá-los no relógio seguinte faz o node:test perder o próximo
    // timer criado (artefato do simulador, não do aplicativo).
    globalThis.fetch = async () => { throw new TypeError('fim do teste'); };
    resumePixPayment(root, order, () => {});
    await flush();
    Object.assign(console, consoleBackup);
    mock.timers.reset();
});

const text = () => root.textContent;
const code = () => root.querySelector('.pix__code')?.textContent ?? null;
const button = (label) => [...root.querySelectorAll('button')].find((b) => b.textContent.includes(label));
const assertNothingLeaked = () => {
    assert.deepEqual(visited, [], 'nenhuma navegação para fora da página');
    assert.ok(!logged.some((line) => line.includes('000201') || line.includes('Maria') || line.includes('AB12CD')),
        'nenhum código PIX, nome ou código do pedido nos logs');
};

// ---------------------------------------------------------------- a camada de requisição

test('createPayment e fetchPayment devolvem a resposta normal e não deixam timer nem cancelamento para trás', async () => {
    routes[POST] = [201, payment()];
    routes[GET] = [200, payment()];

    assert.equal((await createPayment('AB12CD')).copyPaste, PIX_CODE);
    assert.equal((await fetchPayment('AB12CD')).copyPaste, PIX_CODE);
    await tick(120_000);

    assert.equal(signals.length, 2);
    assert.ok(signals.every((signal) => signal && signal.aborted === false), 'requisição concluída não é cancelada depois');
});

test('sem resposta, cada chamada termina no seu limite com um erro próprio e cancela a requisição', async () => {
    routes[POST] = never;
    routes[GET] = never;
    const outcomes = {};
    createPayment('AB12CD').catch((err) => { outcomes.post = err; });
    fetchPayment('AB12CD').catch((err) => { outcomes.get = err; });

    await tick(FETCH_TIMEOUT_MS - 500);
    assert.deepEqual(outcomes, {}, 'antes do limite nada é decidido');
    await tick(500);
    assert.ok(outcomes.get instanceof RequestTimeoutError);
    assert.equal(outcomes.post, undefined, 'a criação tem um limite maior que a consulta');
    await tick(CREATE_TIMEOUT_MS - FETCH_TIMEOUT_MS);
    assert.ok(outcomes.post instanceof RequestTimeoutError);
    assert.ok(signals.every((signal) => signal.aborted), 'as duas requisições foram canceladas');
});

test('tempo esgotado, falha de rede e resposta HTTP são erros diferentes', async () => {
    routes[GET] = sequence(new TypeError('Failed to fetch'), NOT_FOUND);

    const network = await fetchPayment('AB12CD').catch((err) => err);
    const http = await fetchPayment('AB12CD').catch((err) => err);

    assert.ok(network instanceof TypeError && !(network instanceof RequestTimeoutError));
    assert.ok(http instanceof ApiRequestError && http.status === 404);
});

// ---------------------------------------------------------------- criação do PIX

test('criação que responde normalmente mostra o código com um único POST e nenhuma consulta de recuperação', async () => {
    routes[POST] = [201, payment()];
    routes[GET] = [200, payment()];

    startPixPayment(root, order, paid);
    await flush();

    assert.equal(code(), PIX_CODE);
    assert.equal(count(POST), 1);
    assert.equal(count(GET), 0);
    assertNothingLeaked();
});

test('criação lenta, mas dentro do limite: avisa que pode demorar e mostra o código quando a resposta chega', async () => {
    const slow = deferred();
    routes[POST] = () => slow.promise;
    routes[GET] = [200, payment()];

    startPixPayment(root, order, paid);
    await tick(CREATE_TIMEOUT_MS - 1_000);
    assert.match(text(), /Estamos preparando seu PIX\. Isso pode levar alguns instantes\./);
    assert.equal(count(GET), 0, 'nenhuma recuperação antes do limite');

    slow.release([201, payment()]);
    await flush();
    assert.equal(code(), PIX_CODE);
    assert.equal(count(POST), 1);
});

test('criação sem resposta: a espera termina no limite e a cobrança que já existe é recuperada por consulta', async () => {
    routes[POST] = never; // o backend criou a cobrança, mas a resposta se perdeu
    routes[GET] = [200, payment()];

    startPixPayment(root, order, paid);
    await tick(CREATE_TIMEOUT_MS);

    assert.equal(code(), PIX_CODE, 'o PIX já criado é exibido');
    assert.equal(count(POST), 1, 'nenhum segundo POST');
    assert.equal(count(GET), 1, 'uma única consulta automática');
    assert.equal(paid.count, 0);
    assertNothingLeaked();
});

test('recuperação que encontra o pagamento confirmado segue a confirmação normal, uma única vez', async () => {
    routes[POST] = never;
    routes[GET] = [200, payment({ status: 'PAID' })];

    startPixPayment(root, order, paid);
    await tick(CREATE_TIMEOUT_MS + 60_000);

    assert.equal(paid.count, 1);
    assert.equal(count(POST), 1);
});

test('recuperação que encontra a cobrança vencida não cria outra sozinha', async () => {
    routes[POST] = never;
    routes[GET] = [200, payment({ status: 'EXPIRED' })];

    startPixPayment(root, order, paid);
    await tick(CREATE_TIMEOUT_MS + 60_000);

    assert.match(text(), /O tempo do PIX acabou/);
    assert.ok(button('Gerar novo PIX'));
    assert.equal(count(POST), 1);
    assert.equal(paid.count, 0);
});

test('consulta 404 logo após o tempo esgotado é inconclusiva: só oferece consultar, nunca gerar outro PIX', async () => {
    routes[POST] = never;
    routes[GET] = NOT_FOUND;

    startPixPayment(root, order, paid);
    await tick(CREATE_TIMEOUT_MS);

    assert.match(text(), /Não conseguimos confirmar a geração do PIX\. Consulte novamente para verificar seu pagamento\./);
    assert.doesNotMatch(text(), /falhou|cancelado|expirou|não foi gerado/i, 'resultado desconhecido não é dado como falha');
    assert.ok(button('Consultar novamente'));
    assert.equal(button('Gerar'), undefined);

    await tick(300_000);
    assert.equal(count(POST), 1, 'cinco minutos depois continua havendo um único POST');
    assert.equal(count(GET), 1, 'e nenhuma consulta automática repetida');
    assert.equal(paid.count, 0);
});

test('consulta manual depois do tempo esgotado encontra o PIX que o backend terminou de criar', async () => {
    routes[POST] = never;
    routes[GET] = sequence(NOT_FOUND, [200, payment()]);

    startPixPayment(root, order, paid);
    await tick(CREATE_TIMEOUT_MS);
    button('Consultar novamente').click();
    await flush();

    assert.equal(code(), PIX_CODE);
    assert.equal(count(POST), 1);
});

test('só depois de uma nova consulta sem cobrança o cliente pode pedir o PIX de novo, por clique', async () => {
    routes[POST] = sequence(never, [201, payment()]);
    routes[GET] = NOT_FOUND;

    startPixPayment(root, order, paid);
    await tick(CREATE_TIMEOUT_MS);
    button('Consultar novamente').click();
    await flush();

    assert.match(text(), /ainda não foi gerado/);
    assert.equal(count(POST), 1, 'oferecer o botão não cria nada');
    button('Gerar PIX').click();
    await flush();
    assert.equal(code(), PIX_CODE);
    assert.equal(count(POST), 2, 'o segundo POST é só o do clique; o backend o trata pela mesma reserva');
});

test('consulta de recuperação sem resposta ou sem rede também termina, com nova consulta manual', async () => {
    for (const failure of [never, new TypeError('Failed to fetch')]) {
        calls = [];
        routes[POST] = never;
        routes[GET] = failure;

        startPixPayment(root, order, paid);
        await tick(CREATE_TIMEOUT_MS + FETCH_TIMEOUT_MS);

        assert.match(text(), /Não conseguimos confirmar a geração do PIX/);
        assert.ok(button('Consultar novamente'));
        assert.equal(count(POST), 1);
        assert.equal(paid.count, 0);
    }
});

test('reserva ainda sem cobrança ou resposta sem código válido: mensagem clara e só consulta', async () => {
    routes[POST] = never;
    routes[GET] = sequence([200, payment({ status: 'CREATED', copyPaste: null })], [200, payment({ copyPaste: '<b>x</b>' })]);

    startPixPayment(root, order, paid);
    await tick(CREATE_TIMEOUT_MS);
    assert.match(text(), /Ainda estamos preparando o seu PIX/);
    assert.equal(code(), null);

    button('Consultar de novo').click();
    await flush();
    assert.match(text(), /não está disponível agora/);
    assert.equal(code(), null);
    assert.equal(root.querySelector('b'), null);
    assert.equal(count(POST), 1);
});

test('resposta da criação que chega depois do tempo esgotado não mexe na tela nem confirma nada', async () => {
    const late = deferred();
    routes[POST] = () => late.promise;
    routes[GET] = sequence(NOT_FOUND, [200, payment()]);

    startPixPayment(root, order, paid);
    await tick(CREATE_TIMEOUT_MS);
    late.release([201, payment({ status: 'PAID' })]);
    await tick(10_000);

    assert.match(text(), /Não conseguimos confirmar a geração do PIX/, 'a resposta atrasada é descartada');
    assert.equal(paid.count, 0, 'só uma consulta ao backend confirma');

    button('Consultar novamente').click();
    await flush();
    assert.equal(code(), PIX_CODE, 'e o PIX válido não se perde: a consulta o encontra');
});

test('clique repetido no mesmo botão dispara uma única requisição', async () => {
    routes[POST] = sequence(never, never);
    routes[GET] = sequence(NOT_FOUND, never);

    startPixPayment(root, order, paid);
    await tick(CREATE_TIMEOUT_MS);
    const consult = button('Consultar novamente');
    consult.click();
    consult.click();
    consult.click();
    await flush();

    assert.equal(count(GET), 2, 'a consulta automática e uma única consulta manual');
    assert.equal(count(POST), 1);
});

test('depois do tempo esgotado o pedido continua lembrado e a página recarregada só consulta', async () => {
    routes[POST] = never;
    routes[GET] = sequence(NOT_FOUND, [200, payment()]);

    startPixPayment(root, order, paid);
    await tick(CREATE_TIMEOUT_MS);
    assert.equal(loadPendingCheckout(), 'AB12CD');

    resumePixPayment(root, order, paid); // o que a página faz ao ser recarregada
    await flush();
    assert.equal(code(), PIX_CODE);
    assert.equal(count(POST), 1);
});

// ---------------------------------------------------------------- consulta e espera

test('ao voltar à página, consulta sem resposta termina no limite e pode ser repetida', async () => {
    routes[GET] = sequence(never, [200, payment()]);

    resumePixPayment(root, order, paid);
    await tick(FETCH_TIMEOUT_MS - 500);
    assert.match(text(), /Consultando o seu pagamento/);
    await tick(500);
    assert.match(text(), /Não conseguimos consultar o seu pagamento agora/);

    button('Tentar de novo').click();
    await flush();
    assert.equal(code(), PIX_CODE);
    assert.equal(count(POST), 0);
});

/** Avança o relógio e devolve o maior número de consultas de pagamento abertas ao mesmo tempo no período. */
const maxOpenGetsDuring = async (ms) => {
    let max = 0;
    for (let elapsed = 0; elapsed < ms; elapsed += 500) {
        await tick(500);
        max = Math.max(max, signals.filter((signal, i) => calls[i] === GET && !signal.aborted).length);
    }
    return max;
};

test('consulta periódica sem resposta: uma por vez, sem confirmar, cancelar nem apagar o código', async () => {
    routes[POST] = [201, payment()];
    routes[GET] = never;

    startPixPayment(root, order, paid);
    await flush();
    const maxOpen = await maxOpenGetsDuring(120_000);

    assert.equal(maxOpen, 1, 'nunca há duas consultas periódicas abertas');
    assert.equal(count(GET), 5, 'cada consulta só começa 4 s depois de a anterior esgotar os 20 s');
    assert.equal(code(), PIX_CODE);
    assert.equal(paid.count, 0);
    assert.equal(count(POST), 1);
    assertNothingLeaked();
});

test('falha repetida não vira avalanche: uma consulta a cada 4 s, nunca em rajada', async () => {
    routes[POST] = [201, payment()];
    routes[GET] = new TypeError('Failed to fetch');

    startPixPayment(root, order, paid);
    await flush();
    await tick(60_000);

    assert.equal(count(GET), 15);
    assert.equal(code(), PIX_CODE);
    assert.equal(count(POST), 1);
});

test('a espera se recupera sozinha: pagamento confirmado depois de um período sem resposta', async () => {
    routes[POST] = [201, payment()];
    routes[GET] = sequence(never, new TypeError('Failed to fetch'), [200, payment({ status: 'PAID' })]);

    startPixPayment(root, order, paid);
    await flush();
    await tick(4_000 + FETCH_TIMEOUT_MS + 4_000 + 4_000);

    assert.equal(paid.count, 1);
    assert.equal(count(GET), 3);
});

test('depois de um estado final ou de sair da tela nenhuma consulta periódica continua', async () => {
    // pago
    routes[POST] = [201, payment()];
    routes[GET] = [200, payment({ status: 'PAID' })];
    startPixPayment(root, order, paid);
    await tick(5_000);
    assert.equal(paid.count, 1);
    let before = count(GET);
    await tick(60_000);
    assert.equal(count(GET), before, 'pago: a espera acabou');

    // cronômetro zerado: a tela de PIX vencido não consulta sozinha
    routes[GET] = [200, payment()];
    startPixPayment(root, order, paid);
    await tick(301_000);
    assert.match(text(), /O tempo do PIX acabou/);
    before = count(GET);
    await tick(60_000);
    assert.equal(count(GET), before, 'vencido na tela: nenhuma consulta automática');

    // consulta em andamento quando a tela muda: a resposta é descartada e não agenda outra
    const pending = deferred();
    routes[POST] = [201, payment()]; // cobrança nova, com prazo a partir de agora
    routes[GET] = sequence(() => pending.promise, new TypeError('Failed to fetch'));
    startPixPayment(root, order, paid);
    await flush();
    await flush();
    assert.equal(code(), PIX_CODE);
    await tick(4_000);
    assert.equal(count(GET), before + 1, 'a consulta periódica está em andamento');
    resumePixPayment(root, order, paid); // o cliente sai da espera (aqui, para uma tela de erro de consulta)
    await flush();
    before = count(GET);
    pending.release([200, payment()]);
    await tick(60_000);
    assert.equal(count(GET), before, 'a consulta antiga não reinicia a espera');
    assert.equal(paid.count, 1);
});

test('consulta pendente da tela anterior nunca recria a tela de pagamento depois da confirmação', async () => {
    const old = deferred();
    routes[POST] = [201, payment()];
    routes[GET] = sequence(() => old.promise, [200, payment({ status: 'PAID' })]);

    startPixPayment(root, order, paid);
    await flush();
    await tick(4_000); // primeira consulta fica pendente
    resumePixPayment(root, order, paid); // nova consulta devolve PAID
    await flush();
    assert.equal(paid.count, 1);
    const afterPaid = root.innerHTML;

    old.release([200, payment({ status: 'EXPIRED' })]);
    await tick(30_000);
    assert.equal(root.innerHTML, afterPaid);
    assert.equal(paid.count, 1);
    assert.equal(count(POST), 1);
});
