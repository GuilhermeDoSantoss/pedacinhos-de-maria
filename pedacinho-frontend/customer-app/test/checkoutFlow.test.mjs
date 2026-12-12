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
const copied = [];
let clipboardWorks = true;
Object.defineProperty(globalThis, 'navigator', {
    value: { clipboard: { writeText: async (text) => { if (!clipboardWorks) throw new Error('negado'); copied.push(text); } } },
    configurable: true,
});
dom.window.document.execCommand = () => false;
dom.window.scrollTo = () => {};

const { startPixPayment, resumePixPayment } = await import('../js/components/pixPayment.js');
const { resumePendingCheckout } = await import('../js/modules/orderForm.js');
const { savePendingCheckout, loadPendingCheckout } = await import('../js/utils/pendingCheckout.js');
const { isUsablePixCode } = await import('../js/components/pixPayment.js');

const START = Date.parse('2026-11-05T12:00:00Z');
const MP_URL = 'https://www.mercadopago.com.br/checkout/v1/redirect?pref_id=123-abc';
// Código fictício no formato do BR Code (começa com 000201); não é pagável.
const PIX_CODE = '00020101021226950014br.gov.bcb.pix2573api.openpix.com.br/api/testaccount/qr/v1/FICTICIO0000000000000000000000005204000053039865406028.905802BR5914PEDACINHO_TEST6009Sao_Paulo6304ABCD';
const PIX_CODE_2 = PIX_CODE.replace('FICTICIO', 'SEGUNDO0');
// Segunda cobrança, criada no instante (simulado) em que é pedida.
const secondCharge = () => [201, payment({ paymentId: 'p2', copyPaste: PIX_CODE_2,
    createdAt: new Date(Date.now()).toISOString(), expiresAt: new Date(Date.now() + 300_000).toISOString() })];
const order = { orderCode: 'AB12CD' };
const baseOrder = (status) => ({
    orderCode: 'AB12CD', status, paymentMode: 'ONLINE', customerName: 'Maria', mealName: 'Feijoada',
    totalPrice: 28.9, paymentMethod: 'PIX', orderType: 'DINE_IN', items: [],
});
const payment = (over = {}) => ({
    paymentId: 'p1', orderCode: 'AB12CD', amount: 28.9, status: 'PENDING', qrCode: null, copyPaste: PIX_CODE,
    checkoutUrl: null, reviewRequired: false,
    createdAt: new Date(START).toISOString(), expiresAt: new Date(START + 300_000).toISOString(), ...over,
});

const flush = async () => { for (let i = 0; i < 6; i += 1) await new Promise((r) => setImmediate(r)); };
const tick = async (ms) => {
    for (let elapsed = 0; elapsed < ms; elapsed += 500) {
        mock.timers.tick(Math.min(500, ms - elapsed));
        await flush();
    }
};

let calls;
let routes;
function stubFetch() {
    calls = [];
    globalThis.fetch = async (url, options = {}) => {
        const key = `${options.method ?? 'GET'} ${new URL(url).pathname.replace('/api/v1', '')}`;
        calls.push(key);
        const handler = routes[key];
        if (!handler) throw new Error(`rota não prevista: ${key}`);
        const out = await (typeof handler === 'function' ? handler() : handler);
        if (out instanceof Error) throw out;
        const [status, body, headers = {}] = out;
        return { ok: status < 300, status, headers: { get: (k) => headers[k] ?? null }, json: async () => body };
    };
}
const sequence = (...items) => () => { const next = items.length > 1 ? items.shift() : items[0]; return typeof next === 'function' ? next() : next; };

let root;
let events;
const onOrderCreated = (e) => events.push(e.detail.status);
beforeEach(() => {
    mock.timers.enable({ apis: ['setTimeout', 'setInterval', 'Date'], now: START });
    localStorage.clear();
    visited.length = 0;
    copied.length = 0;
    clipboardWorks = true;
    fakeLocation.search = '';
    document.body.innerHTML = `
        <section id="step-menu" class="step"></section>
        <section id="step-pix" class="step hidden"></section>
        <section id="step-confirmation" class="step hidden"></section>`;
    root = document.getElementById('step-pix');
    events = [];
    window.addEventListener('order-created', onOrderCreated);
    routes = {};
    stubFetch();
});
afterEach(() => {
    window.removeEventListener('order-created', onOrderCreated);
    mock.timers.reset();
});

const visible = (id) => !document.getElementById(id).classList.contains('hidden');
const button = (label) => [...document.querySelectorAll('button')].find((b) => b.textContent.includes(label));
const paid = () => { paid.count += 1; };
paid.count = 0;
beforeEach(() => { paid.count = 0; });

// ---------------------------------------------------------------- PIX Copia e Cola na própria página

const posts = () => calls.filter((c) => c.startsWith('POST')).length;
const gets = () => calls.filter((c) => c === 'GET /orders/AB12CD/payment').length;
const code = () => root.querySelector('.pix__code');
const deferred = () => { let resolve; const promise = new Promise((r) => { resolve = r; }); return { promise, resolve }; };
const clickEveryButton = async () => { for (const b of [...root.querySelectorAll('button')]) { b.click(); await flush(); } };

test('o PIX Copia e Cola aparece na própria página, com valor, instruções, prazo e status, sem nenhum campo', async () => {
    routes['POST /orders/AB12CD/payment'] = [201, payment()];
    routes['GET /orders/AB12CD/payment'] = [200, payment()];

    startPixPayment(root, order, paid);
    await flush();

    assert.equal(code().textContent, PIX_CODE, 'o código é exibido exatamente como veio');
    assert.match(root.textContent, /Pedido AB12CD/);
    assert.match(root.textContent, /28,90/);
    assert.match(root.textContent, /Pix Copia e Cola/);
    assert.match(root.textContent, /Você tem 5:00 para pagar/);
    assert.match(root.textContent, /Aguardando o pagamento/);
    assert.ok(button('Copiar código PIX'));
    assert.equal(root.querySelector('input, select, textarea'), null, 'nenhum campo: sem e-mail, CPF, login ou cadastro');
    assert.equal(root.querySelector('a, iframe, img, form'), null, 'nenhum link, quadro, imagem ou formulário');
    assert.doesNotMatch(root.textContent, /Mercado Pago|redirecion/i);
    assert.equal(loadPendingCheckout(), 'AB12CD', 'o pedido fica lembrado para o caso de a página ser recarregada');
    assert.equal(posts(), 1);
});

test('o botão copia exatamente o código recebido e informa o resultado', async () => {
    routes['POST /orders/AB12CD/payment'] = [201, payment()];
    routes['GET /orders/AB12CD/payment'] = [200, payment()];
    startPixPayment(root, order, paid);
    await flush();

    button('Copiar código PIX').click();
    await flush();

    assert.deepEqual(copied, [PIX_CODE]);
    assert.match(root.querySelector('[role="status"]').textContent, /Código copiado/);
    assert.equal(paid.count, 0, 'copiar não confirma pagamento');

    clipboardWorks = false;
    button('Copiar código PIX').click();
    await flush();

    assert.deepEqual(copied, [PIX_CODE]);
    assert.match(root.querySelector('[role="status"]').textContent, /Não foi possível copiar/);
    assert.equal(code().textContent, PIX_CODE, 'o código continua na tela para a cópia manual');
});

test('sem copyPaste nada é exibido como código: aviso de indisponibilidade, sem alternativa externa', async () => {
    for (const copyPaste of [null, undefined, '', '   ']) {
        routes['POST /orders/AB12CD/payment'] = [201, payment({ copyPaste })];
        routes['GET /orders/AB12CD/payment'] = [200, payment({ copyPaste })];

        startPixPayment(root, order, paid);
        await tick(10_000);

        assert.equal(code(), null, String(copyPaste));
        assert.equal(button('Copiar código PIX'), undefined);
        assert.match(root.textContent, /não está disponível/);
        assert.equal(paid.count, 0);
        assert.deepEqual(visited, []);
    }
});

test('copyPaste fora do formato do PIX nunca é exibido nem copiável', async () => {
    const invalid = [
        'abc', 'PIX-123', '000201', `${PIX_CODE}\nlinha`, `${PIX_CODE}\u0000`, `000201${'9'.repeat(2000)}`,
        `000201 ${'ç'.repeat(60)}`, MP_URL, '<script>alert(1)</script>', 123456, { code: PIX_CODE }, [PIX_CODE], true,
    ];
    for (const copyPaste of invalid) {
        assert.equal(isUsablePixCode(copyPaste), false, String(copyPaste).slice(0, 30));
        routes['POST /orders/AB12CD/payment'] = [201, payment({ copyPaste })];
        startPixPayment(root, order, paid);
        await flush();
        assert.equal(code(), null);
        assert.match(root.textContent, /não está disponível/);
    }
    assert.equal(isUsablePixCode(PIX_CODE), true);
    assert.equal(isUsablePixCode('00020126FAKE-PIX-5c1e9e2a-6b3e-4b9b-9c3a-1a2b3c4d5e6f'), true, 'código do gateway simulado de desenvolvimento');
});

test('resposta só com checkoutUrl: nenhum redirecionamento, nenhum botão para sair do site', async () => {
    routes['POST /orders/AB12CD/payment'] = [201, payment({ copyPaste: null, checkoutUrl: MP_URL })];
    routes['GET /orders/AB12CD/payment'] = [200, payment({ copyPaste: null, checkoutUrl: MP_URL })];

    startPixPayment(root, order, paid);
    await tick(30_000);
    await clickEveryButton();
    await tick(5_000);

    assert.deepEqual(visited, []);
    assert.equal(code(), null);
    assert.doesNotMatch(root.textContent, /Mercado Pago|Ir para o pagamento/);
    assert.match(root.textContent, /não está disponível/);
    assert.ok(!root.innerHTML.includes('mercadopago'));
});

test('resposta com copyPaste e checkoutUrl: o código aparece e nenhum timer ou clique navega para fora', async () => {
    routes['POST /orders/AB12CD/payment'] = [201, payment({ checkoutUrl: MP_URL })];
    routes['GET /orders/AB12CD/payment'] = [200, payment({ checkoutUrl: MP_URL })];

    startPixPayment(root, order, paid);
    await tick(30_000);
    await clickEveryButton();
    await tick(5_000);

    assert.equal(code().textContent, PIX_CODE);
    assert.deepEqual(visited, []);
    assert.ok(!root.innerHTML.includes('mercadopago'));
});

test('HTML ou script em qualquer campo da resposta é mostrado como texto, nunca interpretado', async () => {
    const hostile = `000201<img src=x onerror="window.hacked=1"><script>window.hacked=1</script>${'0'.repeat(30)}`;
    routes['POST /orders/AB12CD/payment'] = [201, payment({ copyPaste: hostile, amount: 28.9 })];
    routes['GET /orders/AB12CD/payment'] = [200, payment({ copyPaste: hostile })];
    startPixPayment(root, { orderCode: '<b>AB12CD</b>' }, paid);
    routes['POST /orders/%3Cb%3EAB12CD%3C/b%3E/payment'] = [201, payment({ copyPaste: hostile })];
    await flush();
    startPixPayment(root, order, paid);
    await flush();

    assert.equal(code().textContent, hostile);
    assert.equal(root.querySelector('img, script, b'), null);

    routes['POST /orders/AB12CD/payment'] = [409, { message: '<img src=x onerror="window.hacked=1">Indisponível' }];
    startPixPayment(root, order, paid);
    await flush();

    assert.ok(root.textContent.includes('<img src=x'));
    assert.equal(root.querySelector('img, script'), null);
    assert.equal(dom.window.hacked, undefined);
});

test('a recusa do backend é mostrada ao cliente com uma nova tentativa manual', async () => {
    const message = 'O pagamento online está indisponível no momento. Procure o atendimento do restaurante.';
    routes['POST /orders/AB12CD/payment'] = [409, { message }];

    startPixPayment(root, order, paid);
    await flush();

    assert.ok(root.textContent.includes(message));
    assert.deepEqual(visited, []);
    assert.ok(button('Tentar de novo'));
    await tick(60_000);
    assert.equal(posts(), 1, 'não repete sozinho');
    assert.equal(loadPendingCheckout(), 'AB12CD', 'o pedido aguardando pagamento continua lembrado');
});

test('falha de rede ou tempo esgotado ao gerar: nada é presumido e a nova tentativa é do cliente', async () => {
    routes['POST /orders/AB12CD/payment'] = sequence(new TypeError('Failed to fetch'), [200, payment()]);
    routes['GET /orders/AB12CD/payment'] = [200, payment()];

    startPixPayment(root, order, paid);
    await tick(30_000);

    assert.match(root.textContent, /Não conseguimos gerar o PIX agora/);
    assert.equal(code(), null);
    assert.equal(paid.count, 0);
    assert.equal(posts(), 1);

    button('Tentar de novo').click();
    await flush();

    assert.equal(posts(), 2, 'o backend devolve a cobrança que já existe, sem duplicar');
    assert.equal(code().textContent, PIX_CODE);
});

// ---------------------------------------------------------------- confirmação, expiração e respostas fora de ordem

test('só o backend confirma: pendente continua pendente, pago encerra a espera uma única vez', async () => {
    routes['POST /orders/AB12CD/payment'] = [201, payment()];
    routes['GET /orders/AB12CD/payment'] = [200, payment()];

    startPixPayment(root, order, paid);
    await tick(30_000);
    await clickEveryButton();

    assert.equal(paid.count, 0);
    assert.equal(code().textContent, PIX_CODE);

    routes['GET /orders/AB12CD/payment'] = [200, payment({ status: 'PAID' })];
    await tick(5_000);
    assert.equal(paid.count, 1);

    const before = gets();
    await tick(30_000);
    assert.equal(gets(), before, 'a consulta periódica para depois da confirmação');
    assert.equal(paid.count, 1);
});

test('falha passageira na consulta periódica não muda a tela nem interrompe a espera', async () => {
    routes['POST /orders/AB12CD/payment'] = [201, payment()];
    routes['GET /orders/AB12CD/payment'] = sequence(new TypeError('Failed to fetch'), [500, { message: 'x' }], [200, payment({ status: 'PAID' })]);

    startPixPayment(root, order, paid);
    await tick(9_000);
    assert.equal(code().textContent, PIX_CODE);
    assert.equal(paid.count, 0);

    await tick(4_000);
    assert.equal(paid.count, 1);
});

test('uma cobrança encerrada pelo backend oferece novo PIX só por ação do cliente', async () => {
    for (const status of ['EXPIRED', 'FAILED', 'CANCELLED']) {
        routes['POST /orders/AB12CD/payment'] = [201, payment()];
        routes['GET /orders/AB12CD/payment'] = [200, payment({ status })];
        const before = posts();

        startPixPayment(root, order, paid);
        await tick(5_000);

        assert.ok(button('Gerar novo PIX'), status);
        assert.equal(code(), null, 'o código encerrado sai da tela');
        await tick(60_000);
        assert.equal(posts(), before + 1, 'nenhuma cobrança nova sem o clique');
    }
});

test('o cronômetro do navegador só informa: ao zerar, tira o código da tela e não cria nem confirma nada', async () => {
    routes['POST /orders/AB12CD/payment'] = sequence([201, payment()], secondCharge);
    routes['GET /orders/AB12CD/payment'] = [200, payment()];

    startPixPayment(root, order, paid);
    await tick(301_000);

    assert.match(root.textContent, /O tempo do PIX acabou/);
    assert.equal(code(), null);
    assert.equal(posts(), 1);
    assert.equal(paid.count, 0);
    const before = gets();
    await tick(30_000);
    assert.equal(gets(), before, 'sem consulta periódica na tela de tempo esgotado');

    button('Gerar novo PIX').click();
    await flush();

    assert.equal(posts(), 2);
    assert.equal(code().textContent, PIX_CODE_2);
});

test('cobrança paga depois do tempo: o clique consulta o backend, que devolve o pagamento confirmado', async () => {
    routes['POST /orders/AB12CD/payment'] = sequence([201, payment()], [200, payment({ status: 'PAID' })]);
    routes['GET /orders/AB12CD/payment'] = [200, payment()];
    startPixPayment(root, order, paid);
    await tick(301_000);

    button('Gerar novo PIX').click();
    await flush();

    assert.equal(paid.count, 1);
    assert.equal(code(), null);
});

test('uma resposta atrasada de consulta antiga nunca sobrescreve a tela mais recente', async () => {
    const slow = deferred();
    const answers = [() => slow.promise, [200, payment()]];
    routes['POST /orders/AB12CD/payment'] = sequence([201, payment()], secondCharge);
    routes['GET /orders/AB12CD/payment'] = () => { const next = answers.length > 1 ? answers.shift() : answers[0]; return typeof next === 'function' ? next() : next; };

    startPixPayment(root, order, paid);
    await tick(301_000);
    assert.match(root.textContent, /O tempo do PIX acabou/);
    button('Gerar novo PIX').click();
    await flush();
    assert.equal(code().textContent, PIX_CODE_2);

    slow.resolve([200, payment({ status: 'EXPIRED' })]);
    await flush();

    assert.equal(code().textContent, PIX_CODE_2, 'a resposta da cobrança antiga é descartada');
    assert.equal(paid.count, 0);
});

test('uma resposta atrasada "pendente" não desfaz a confirmação já recebida', async () => {
    const slow = deferred();
    const answers = [() => slow.promise, [200, payment({ status: 'PAID' })]];
    routes['POST /orders/AB12CD/payment'] = [201, payment()];
    routes['GET /orders/AB12CD/payment'] = () => { const next = answers.length > 1 ? answers.shift() : answers[0]; return typeof next === 'function' ? next() : next; };

    startPixPayment(root, order, paid);
    await tick(30_000); // a consulta lenta esgota o tempo (20 s) e a seguinte recebe "pago"
    assert.equal(paid.count, 1);
    const shown = root.innerHTML;

    slow.resolve([200, payment({ status: 'EXPIRED' })]);
    await flush();

    assert.equal(paid.count, 1);
    assert.equal(root.innerHTML, shown, 'a resposta antiga não redesenha nada');
});

test('estado que não é "aguardando pagamento" nunca mostra código para pagar', async () => {
    for (const status of ['REFUNDED', 'CREATED', 'ALGO_NOVO', undefined]) {
        routes['POST /orders/AB12CD/payment'] = [200, payment({ status })];
        startPixPayment(root, order, paid);
        await flush();
        assert.equal(code(), null, String(status));
        assert.equal(paid.count, 0);
    }
});

test('datas inválidas na resposta não quebram a tela nem mostram prazo falso', async () => {
    routes['POST /orders/AB12CD/payment'] = [201, payment({ expiresAt: null, createdAt: 'ontem' })];
    routes['GET /orders/AB12CD/payment'] = [200, payment({ expiresAt: null })];

    startPixPayment(root, order, paid);
    await tick(10_000);

    assert.equal(code().textContent, PIX_CODE);
    assert.doesNotMatch(root.textContent, /NaN|Você tem/);
});

test('a tela é acessível: título, botão de verdade e avisos anunciados', async () => {
    routes['POST /orders/AB12CD/payment'] = [201, payment()];
    routes['GET /orders/AB12CD/payment'] = [200, payment()];
    startPixPayment(root, order, paid);
    await flush();

    assert.equal(root.querySelector('h2').textContent, 'Pague com PIX');
    assert.equal(button('Copiar código PIX').type, 'button');
    assert.match(root.querySelector('[aria-live="polite"]').textContent, /Aguardando o pagamento/);
    assert.ok(root.querySelector('[role="status"]'));
    assert.ok(code().getAttribute('aria-label'));
});

// ---------------------------------------------------------------- página recarregada ou reaberta

test('voltar à página só consulta: mostra o mesmo código e não cria cobrança', async () => {
    routes['GET /orders/AB12CD/payment'] = [200, payment({ checkoutUrl: MP_URL })];

    await resumePixPayment(root, order, paid);
    await tick(10_000);

    assert.equal(code().textContent, PIX_CODE);
    assert.deepEqual(visited, []);
    assert.equal(posts(), 0);
});

test('pedido sem cobrança ao voltar: o PIX só é gerado por ação do cliente', async () => {
    routes['GET /orders/AB12CD/payment'] = [404, { message: 'Pagamento não encontrado' }];
    routes['POST /orders/AB12CD/payment'] = [201, payment()];

    await resumePixPayment(root, order, paid);
    await tick(30_000);

    assert.equal(posts(), 0);
    assert.equal(code(), null);

    button('Gerar PIX').click();
    await flush();

    assert.equal(posts(), 1);
    assert.equal(code().textContent, PIX_CODE);
});

test('falha ao consultar na volta: nada é criado e o cliente pode consultar de novo', async () => {
    routes['GET /orders/AB12CD/payment'] = sequence(new TypeError('Failed to fetch'), [200, payment()]);

    await resumePixPayment(root, order, paid);
    await tick(20_000);

    assert.match(root.textContent, /Não conseguimos consultar/);
    assert.equal(posts(), 0);

    button('Tentar de novo').click();
    await flush();

    assert.equal(posts(), 0);
    assert.equal(code().textContent, PIX_CODE);
});

test('página recarregada com pedido aguardando pagamento volta à tela do PIX sem criar cobrança', async () => {
    savePendingCheckout('AB12CD');
    fakeLocation.search = '?status=approved&external_reference=p1&payment_id=999';
    routes['GET /orders/AB12CD'] = [200, baseOrder('PENDING_PAYMENT')];
    routes['GET /orders/AB12CD/payment'] = [200, payment()];

    await resumePendingCheckout();
    await flush();

    assert.ok(visible('step-pix'));
    assert.equal(visible('step-confirmation'), false, 'parâmetros na URL não confirmam nada');
    assert.equal(code().textContent, PIX_CODE);
    assert.equal(posts(), 0);
    assert.deepEqual(events, []);
});

test('pagamento confirmado e pedido liberado: abre a confirmação e limpa a lembrança', async () => {
    savePendingCheckout('AB12CD');
    routes['GET /orders/AB12CD'] = sequence([200, baseOrder('PENDING_PAYMENT')], [200, baseOrder('RECEIVED')]);
    routes['GET /orders/AB12CD/payment'] = [200, payment({ status: 'PAID' })];

    await resumePendingCheckout();
    await tick(2_000);

    assert.ok(visible('step-confirmation'));
    assert.deepEqual(events, ['RECEIVED']);
    assert.equal(loadPendingCheckout(), null);
});

test('pagamento confirmado mas pedido ainda não liberado: não abre a confirmação e orienta o cliente', async () => {
    savePendingCheckout('AB12CD');
    routes['GET /orders/AB12CD'] = [200, baseOrder('PENDING_PAYMENT')];
    routes['GET /orders/AB12CD/payment'] = [200, payment({ status: 'PAID' })];

    await resumePendingCheckout();
    await tick(40_000);

    assert.equal(visible('step-confirmation'), false);
    assert.match(root.textContent, /Recebemos o seu pagamento/);
    assert.deepEqual(events, []);
});

test('pagamento confirmado com o pedido cancelado não é tratado como confirmação', async () => {
    savePendingCheckout('AB12CD');
    routes['GET /orders/AB12CD'] = sequence([200, baseOrder('PENDING_PAYMENT')], [200, baseOrder('CANCELLED')]);
    routes['GET /orders/AB12CD/payment'] = [200, payment({ status: 'PAID' })];

    await resumePendingCheckout();
    await tick(2_000);

    assert.equal(visible('step-confirmation'), false);
    assert.match(root.textContent, /cancelado/);
    assert.deepEqual(events, []);
    assert.equal(loadPendingCheckout(), null);
});

test('pedido já liberado volta direto para a confirmação; entregue ou cancelado só limpa a lembrança', async () => {
    savePendingCheckout('AB12CD');
    routes['GET /orders/AB12CD'] = [200, baseOrder('PREPARING')];
    await resumePendingCheckout();
    assert.ok(visible('step-confirmation'));
    assert.equal(loadPendingCheckout(), null);

    for (const status of ['DELIVERED', 'CANCELLED']) {
        document.getElementById('step-confirmation').classList.add('hidden');
        savePendingCheckout('AB12CD');
        routes['GET /orders/AB12CD'] = [200, baseOrder(status)];
        await resumePendingCheckout();
        assert.equal(visible('step-confirmation'), status === 'DELIVERED' ? true : false, status);
        assert.equal(loadPendingCheckout(), null, status);
    }
});

test('falha de rede ao recuperar mantém a lembrança; pedido inexistente a limpa', async () => {
    savePendingCheckout('AB12CD');
    routes['GET /orders/AB12CD'] = new TypeError('Failed to fetch');
    await resumePendingCheckout();
    assert.equal(loadPendingCheckout(), 'AB12CD');

    routes['GET /orders/AB12CD'] = [404, { message: 'não encontrado' }];
    await resumePendingCheckout();
    assert.equal(loadPendingCheckout(), null);
});

test('sem lembrança guardada nada é consultado, mesmo com parâmetros de "aprovado" na URL', async () => {
    fakeLocation.search = '?status=approved';
    await resumePendingCheckout();
    assert.deepEqual(calls, []);
    assert.equal(visible('step-confirmation'), false);
});
