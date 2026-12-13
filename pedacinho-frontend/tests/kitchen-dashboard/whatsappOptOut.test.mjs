import test from 'node:test';
import assert from 'node:assert/strict';
import {
    createOptOutRecorder, describeOptOutFailure, optOutConfirmationText, normalizeOrderCode,
    OPT_OUT_OK, OPT_OUT_CANCELLED, OPT_OUT_INVALID_CODE, OPT_OUT_UNCERTAIN,
} from '../../kitchen-dashboard/js/modules/whatsappOptOut.js';

// valores fictícios
const CODE = 'PM-K7R2M9QX';
const TOKEN = 'eyJhbGciOiJIUzI1NiJ9.token-ficticio.assinatura';
const PHONE = '21999998888';

function apiError(status, apiMessage = null) {
    const error = new Error(apiMessage || 'erro');
    error.status = status;
    error.apiMessage = apiMessage;
    return error;
}

function setup({ outcomes = [], confirm = true, authHandled = false } = {}) {
    const calls = { revoke: [], ask: [], results: [], busy: [], auth: [] };
    const queue = [...outcomes];
    const recordOptOut = createOptOutRecorder({
        revoke: async (orderCode) => {
            calls.revoke.push(orderCode);
            const next = queue.shift();
            if (typeof next === 'function') return next();
            if (next instanceof Error) throw next;
        },
        askConfirmation: async (orderCode) => {
            calls.ask.push(orderCode);
            return typeof confirm === 'function' ? confirm(orderCode) : confirm;
        },
        showResult: (orderCode, result) => calls.results.push({ orderCode, ...result }),
        setBusy: (orderCode, busy) => calls.busy.push([orderCode, busy]),
        handleAuthError: (error) => {
            calls.auth.push(error.status);
            return authHandled && (error.status === 401 || error.status === 403);
        },
    });
    return { calls, recordOptOut };
}

// ---------- normalização do código ----------

test('normalizeOrderCode: tira espaços das pontas e põe em maiúsculas o formato atual PM-XXXXXXXX', () => {
    assert.equal(normalizeOrderCode('  pm-k7r2m9qx \n'), CODE);
    assert.equal(normalizeOrderCode(CODE), CODE);
});

test('normalizeOrderCode: código legado no formato aceito pelo backend passa sem mudar maiúsculas/minúsculas', () => {
    assert.equal(normalizeOrderCode(' abc-123_x '), 'abc-123_x');
    assert.equal(normalizeOrderCode('PEDIDO42'), 'PEDIDO42');
});

test('normalizeOrderCode: vazio, só espaços, caracteres fora do contrato ou mais de 32 caracteres viram null', () => {
    for (const value of [undefined, null, '', '   ', 'PM K7R2', 'PM-1/../x', 'PM-1?a=b', 'PM-1%2F', '<script>',
        'A'.repeat(33), 123, {}]) {
        assert.equal(normalizeOrderCode(value), null, String(value));
    }
    assert.equal(normalizeOrderCode('A'.repeat(32)), 'A'.repeat(32));
});

// ---------- fluxo ----------

test('código vazio ou inválido: não pergunta, não chama a API, não mexe no busy e avisa', async () => {
    for (const raw of ['', '   ', 'PM 1', null]) {
        const { calls, recordOptOut } = setup();
        const result = await recordOptOut(raw);

        assert.deepEqual(calls.revoke, []);
        assert.deepEqual(calls.ask, []);
        assert.deepEqual(calls.busy, []);
        assert.equal(result.recorded, false);
        assert.equal(result.text, OPT_OUT_INVALID_CODE);
        assert.equal(calls.results.length, 1);
    }
});

test('cancelar a confirmação não chama a API e diz que nada foi alterado', async () => {
    const { calls, recordOptOut } = setup({ confirm: false });

    const result = await recordOptOut(' pm-k7r2m9qx ');

    assert.deepEqual(calls.ask, [CODE]);
    assert.deepEqual(calls.revoke, []);
    assert.deepEqual(result, { kind: 'info', text: OPT_OUT_CANCELLED, recorded: false });
    assert.deepEqual(calls.busy, [[CODE, true], [CODE, false]]);
});

test('só uma resposta estritamente true confirma (valores "truthy" não contam)', async () => {
    for (const answer of ['sim', 1, {}, undefined, null]) {
        // pela função: com { confirm: undefined } o valor padrão do setup (true) entraria no lugar
        const { calls, recordOptOut } = setup({ confirm: () => answer });
        await recordOptOut(CODE);
        assert.deepEqual(calls.revoke, [], String(answer));
    }
});

test('confirmado e 204: exatamente uma chamada, com o código normalizado, e resultado de sucesso', async () => {
    const { calls, recordOptOut } = setup();

    const result = await recordOptOut('pm-k7r2m9qx');

    assert.deepEqual(calls.revoke, [CODE]);
    assert.deepEqual(result, { kind: 'ok', text: OPT_OUT_OK, recorded: true });
    assert.deepEqual(calls.results, [{ orderCode: CODE, kind: 'ok', text: OPT_OUT_OK, recorded: true }]);
    assert.deepEqual(calls.auth, []);
});

test('busy fica ativo durante a chamada e é liberado depois do sucesso', async () => {
    let release;
    const pending = new Promise((resolve) => { release = resolve; });
    const { calls, recordOptOut } = setup({ outcomes: [() => pending] });

    const running = recordOptOut(CODE);
    await new Promise((resolve) => setImmediate(resolve));
    assert.deepEqual(calls.busy, [[CODE, true]]);

    release();
    await running;
    assert.deepEqual(calls.busy, [[CODE, true], [CODE, false]]);
});

test('busy é liberado mesmo quando a chamada falha ou quando a confirmação lança erro', async () => {
    const failing = setup({ outcomes: [apiError(500)] });
    await failing.recordOptOut(CODE);
    assert.deepEqual(failing.calls.busy, [[CODE, true], [CODE, false]]);

    const broken = setup({ confirm: () => { throw new Error('diálogo indisponível'); } });
    await assert.rejects(broken.recordOptOut(CODE));
    assert.deepEqual(broken.calls.busy, [[CODE, true], [CODE, false]]);
    assert.deepEqual(broken.calls.revoke, []);
});

test('cliques repetidos no mesmo pedido enquanto o anterior não terminou são ignorados (inclusive durante a confirmação)', async () => {
    let release;
    const pending = new Promise((resolve) => { release = resolve; });
    const { calls, recordOptOut } = setup({ outcomes: [() => pending] });

    const first = recordOptOut(CODE);
    const duringRequest = await Promise.race([recordOptOut(' pm-k7r2m9qx '), new Promise((r) => setImmediate(() => r('pendente')))]);
    release();
    await first;

    assert.equal(duringRequest, null, 'o clique repetido termina na hora, sem efeito');
    assert.deepEqual(calls.ask, [CODE]);
    assert.deepEqual(calls.revoke, [CODE]);

    // terminado, um novo clique volta a ser aceito (repetir é seguro: o backend é idempotente)
    await recordOptOut(CODE);
    assert.deepEqual(calls.revoke, [CODE, CODE]);
});

test('pedidos diferentes podem ser registrados ao mesmo tempo', async () => {
    const { calls, recordOptOut } = setup();
    await Promise.all([recordOptOut(CODE), recordOptOut('PM-H4T8W2ZN')]);
    assert.deepEqual(calls.revoke.sort(), ['PM-H4T8W2ZN', CODE]);
});

test('401/403: delega ao handleAuthError e não mostra nada nem marca como registrado', async () => {
    for (const status of [401, 403]) {
        const { calls, recordOptOut } = setup({ outcomes: [apiError(status)], authHandled: true });
        const result = await recordOptOut(CODE);

        assert.deepEqual(calls.auth, [status]);
        assert.deepEqual(calls.results, []);
        assert.equal(result, null);
        assert.deepEqual(calls.busy, [[CODE, true], [CODE, false]]);
    }
});

test('erros com resposta definitiva (404, 422) mostram a mensagem e não marcam como registrado', async () => {
    const notFound = setup({ outcomes: [apiError(404, 'Pedido não encontrado: PM-K7R2M9QX')] });
    const r404 = await notFound.recordOptOut(CODE);
    assert.equal(r404.recorded, false);
    assert.match(r404.text, /não encontrado/i);

    const noPhone = setup({ outcomes: [apiError(422, 'Pedido PM-K7R2M9QX não possui telefone de contato válido cadastrado')] });
    const r422 = await noPhone.recordOptOut(CODE);
    assert.equal(r422.recorded, false);
    assert.equal(r422.text, 'Pedido PM-K7R2M9QX não possui telefone de contato válido cadastrado');
});

test('500, 502, 503, 504 e falha de rede: resultado incerto, nunca "não registrado", e repetir é seguro', async () => {
    for (const error of [apiError(500, 'Ocorreu um erro inesperado.'), apiError(502), apiError(503), apiError(504),
        Object.assign(new TypeError('Failed to fetch'), { status: undefined })]) {
        const { recordOptOut } = setup({ outcomes: [error] });
        const result = await recordOptOut(CODE);

        assert.equal(result.recorded, null, String(error.status));
        assert.equal(result.text, OPT_OUT_UNCERTAIN);
        assert.doesNotMatch(result.text, /não (foi )?registrad/i);
        assert.match(result.text, /repetir é seguro/i);
    }
});

// ---------- descrição das falhas ----------

test('describeOptOutFailure: 404 sem mensagem da API, 422 sem mensagem, status inesperado e erro sem nada', () => {
    assert.deepEqual(describeOptOutFailure(apiError(404)), { kind: 'error', text: 'Pedido não encontrado. Confira o código.', recorded: false });
    assert.equal(describeOptOutFailure(apiError(422)).text, 'Este pedido não tem telefone válido; não há o que registrar.');
    assert.equal(describeOptOutFailure(apiError(422)).recorded, false);

    const unexpected = describeOptOutFailure(apiError(418, 'texto qualquer'));
    assert.equal(unexpected.recorded, null, 'status inesperado: não dá para afirmar o resultado');
    assert.equal(unexpected.text, OPT_OUT_UNCERTAIN);

    assert.equal(describeOptOutFailure(undefined).text, OPT_OUT_UNCERTAIN);
    assert.equal(describeOptOutFailure(apiError(401)).text, 'Sessão expirada ou sem permissão. Entre novamente.');
    assert.equal(describeOptOutFailure(apiError(403)).recorded, false);
});

test('describeOptOutFailure: a mensagem genérica do 500 do backend não substitui o aviso de resultado incerto', () => {
    assert.equal(describeOptOutFailure(apiError(500, 'Ocorreu um erro inesperado. Tente novamente em instantes.')).text,
        OPT_OUT_UNCERTAIN);
});

// ---------- textos ----------

test('o texto da confirmação cita o pedido, a abrangência (todos os pedidos do telefone), a irreversibilidade e que nada muda no pedido ou no pagamento', () => {
    const text = optOutConfirmationText(CODE);
    assert.match(text, /PM-K7R2M9QX/);
    assert.match(text, /não quer mais receber avisos por WhatsApp/);
    assert.match(text, /todos os pedidos/);
    assert.match(text, /não pode ser desfeito/);
    assert.match(text, /não altera o pedido nem o pagamento/i);
});

test('os textos de sucesso e de cancelamento não prometem o que não aconteceu', () => {
    assert.match(OPT_OUT_OK, /registrada/);
    assert.doesNotMatch(OPT_OUT_OK, /pedido|pagamento/i);
    assert.match(OPT_OUT_CANCELLED, /Nada foi alterado/);
});

// ---------- privacidade ----------

test('o módulo não escreve nada no console (código, telefone e token nunca vão para log)', async () => {
    const original = { log: console.log, info: console.info, warn: console.warn, error: console.error, debug: console.debug };
    const written = [];
    for (const level of Object.keys(original)) console[level] = (...args) => written.push(args);
    try {
        for (const outcome of [undefined, apiError(404), apiError(422), apiError(500), apiError(401), new TypeError('rede')]) {
            const { recordOptOut } = setup({ outcomes: [outcome], authHandled: true });
            await recordOptOut(`  ${CODE.toLowerCase()} `);
        }
        describeOptOutFailure(Object.assign(apiError(500), { token: TOKEN, phone: PHONE }));
        await setup({ confirm: false }).recordOptOut(CODE);
    } finally {
        Object.assign(console, original);
    }
    assert.deepEqual(written, []);
});

test('os resultados nunca carregam o objeto de erro nem campos extras', async () => {
    const { calls, recordOptOut } = setup({ outcomes: [Object.assign(apiError(500), { token: TOKEN, phone: PHONE })] });
    await recordOptOut(CODE);
    assert.deepEqual(Object.keys(calls.results[0]).sort(), ['kind', 'orderCode', 'recorded', 'text']);
    assert.doesNotMatch(JSON.stringify(calls.results), new RegExp(`${TOKEN}|${PHONE}`));
});
