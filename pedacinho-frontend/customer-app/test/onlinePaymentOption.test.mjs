import test from 'node:test';
import assert from 'node:assert/strict';
import { JSDOM } from 'jsdom';

const dom = new JSDOM('<!doctype html><body></body>', { url: 'http://localhost/' });
globalThis.window = dom.window;
globalThis.document = dom.window.document;
globalThis.Node = dom.window.Node;

const { createOnlinePaymentOption } = await import('../js/modules/onlinePaymentOption.js');
const { AVAILABILITY } = await import('../js/utils/paymentAvailability.js');

function setup(checker) {
    document.body.innerHTML = `
        <button id="online" disabled aria-disabled="true">PIX</button>
        <button id="counter">Balcão</button>
        <p id="note" class="hidden"></p>`;
    const button = document.getElementById('online');
    const note = document.getElementById('note');
    return { option: createOnlinePaymentOption({ button, note, checker }), button, note, counter: document.getElementById('counter') };
}

const fixedChecker = (state) => ({ peek: () => null, check: async () => state });

test('disponível: habilita a opção e esconde o aviso', async () => {
    const { option, button, note } = setup(fixedChecker(AVAILABILITY.AVAILABLE));
    await option.refresh();
    assert.equal(button.disabled, false);
    assert.equal(button.getAttribute('aria-disabled'), 'false');
    assert.ok(note.classList.contains('hidden'));
});

test('indisponível ou desconhecido: desabilita a opção com uma mensagem simples e o balcão segue acessível', async () => {
    for (const [state, text] of [[AVAILABILITY.UNAVAILABLE, 'indisponível'], [AVAILABILITY.UNKNOWN, 'Não foi possível verificar']]) {
        const { option, button, note, counter } = setup(fixedChecker(state));
        await option.refresh();
        assert.equal(button.disabled, true, state);
        assert.equal(button.getAttribute('aria-disabled'), 'true');
        assert.ok(!note.classList.contains('hidden'));
        assert.ok(note.textContent.includes(text), note.textContent);
        assert.ok(note.textContent.includes('balcão'));
        assert.equal(counter.disabled, false);
    }
});

test('enquanto verifica, a opção fica desabilitada e mostra "verificando"', async () => {
    let release;
    const checker = { peek: () => null, check: () => new Promise((resolve) => { release = resolve; }) };
    const { option, button, note } = setup(checker);
    const pending = option.refresh();
    assert.equal(button.disabled, true);
    assert.match(note.textContent, /Verificando/);
    release(AVAILABILITY.AVAILABLE);
    await pending;
    assert.equal(button.disabled, false);
});

test('mostra de imediato o último resultado conhecido enquanto atualiza', async () => {
    let release;
    const checker = { peek: () => AVAILABILITY.AVAILABLE, check: () => new Promise((resolve) => { release = resolve; }) };
    const { option, button } = setup(checker);
    const pending = option.refresh();
    assert.equal(button.disabled, false);
    release(AVAILABILITY.UNAVAILABLE);
    await pending;
    assert.equal(button.disabled, true);
});

test('ensureAvailable devolve true só para "disponível" e atualiza a tela', async () => {
    const states = [AVAILABILITY.AVAILABLE, AVAILABILITY.UNAVAILABLE, AVAILABILITY.UNKNOWN];
    const checker = { peek: () => null, check: async () => states.shift() };
    const { option, button } = setup(checker);
    assert.equal(await option.ensureAvailable(), true);
    assert.equal(button.disabled, false);
    assert.equal(await option.ensureAvailable(), false);
    assert.equal(button.disabled, true);
    assert.equal(await option.ensureAvailable(), false);
});

test('quando duas verificações se cruzam, vale a última', async () => {
    const releases = [];
    const checker = { peek: () => null, check: () => new Promise((resolve) => releases.push(resolve)) };
    const { option, button } = setup(checker);
    const first = option.refresh();
    const second = option.refresh();
    releases[1](AVAILABILITY.UNAVAILABLE);
    await second;
    releases[0](AVAILABILITY.AVAILABLE);
    await first;
    assert.equal(button.disabled, true, 'a resposta atrasada da primeira não reabre o PIX');
});
