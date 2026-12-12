import test from 'node:test';
import assert from 'node:assert/strict';
import {
    createReadyNotifier, describeWhatsAppFailure, resendConfirmationText, NOTICE_OK, NOTICE_CANCELLED,
} from '../../kitchen-dashboard/js/modules/whatsappNotifier.js';

function apiError(status, apiMessage = null) {
    const error = new Error(apiMessage || 'erro');
    error.status = status;
    error.apiMessage = apiMessage;
    return error;
}

function setup({ sends = [], confirm = false, authHandled = false } = {}) {
    const calls = { send: [], ask: [], results: [], busy: [], auth: [] };
    const queue = [...sends];
    const notifyReady = createReadyNotifier({
        send: async (orderCode, options) => {
            calls.send.push({ orderCode, ...options });
            const next = queue.shift();
            if (next instanceof Error) throw next;
        },
        askResendConfirmation: async (orderCode) => {
            calls.ask.push(orderCode);
            return typeof confirm === 'function' ? confirm() : confirm;
        },
        showResult: (orderCode, result) => calls.results.push({ orderCode, ...result }),
        setBusy: (orderCode, busy) => calls.busy.push([orderCode, busy]),
        handleAuthError: (error) => {
            calls.auth.push(error.status);
            return authHandled && (error.status === 401 || error.status === 403);
        },
    });
    return { calls, notifyReady };
}

test('sucesso: uma chamada sem confirmação, aviso de "aceito" que não promete entrega', async () => {
    const { calls, notifyReady } = setup();
    await notifyReady('PM-1');

    assert.deepEqual(calls.send, [{ orderCode: 'PM-1', confirmResend: false }]);
    assert.deepEqual(calls.results, [{ orderCode: 'PM-1', kind: 'ok', text: NOTICE_OK }]);
    assert.match(NOTICE_OK, /aceito pelo WhatsApp/);
    assert.match(NOTICE_OK, /não confirma/);
    assert.doesNotMatch(NOTICE_OK, /entregue/i);
    assert.equal(calls.ask.length, 0);
});

test('428 e o funcionário confirma: segunda chamada com confirmResend=true, exatamente uma vez', async () => {
    const { calls, notifyReady } = setup({ sends: [apiError(428, 'pode já ter sido enviado'), undefined], confirm: true });
    await notifyReady('PM-1');

    assert.deepEqual(calls.send, [
        { orderCode: 'PM-1', confirmResend: false },
        { orderCode: 'PM-1', confirmResend: true },
    ]);
    assert.deepEqual(calls.ask, ['PM-1']);
    assert.equal(calls.results.at(-1).kind, 'ok');
});

test('428 e o funcionário recusa: nada é reenviado', async () => {
    const { calls, notifyReady } = setup({ sends: [apiError(428)], confirm: false });
    await notifyReady('PM-1');

    assert.equal(calls.send.length, 1);
    assert.deepEqual(calls.results, [{ orderCode: 'PM-1', kind: 'info', text: NOTICE_CANCELLED }]);
});

test('só uma resposta estritamente afirmativa confirma (nada de valor "truthy" qualquer)', async () => {
    for (const answer of [undefined, null, 0, '', 'sim', 1]) {
        const { calls, notifyReady } = setup({ sends: [apiError(428)], confirm: () => answer });
        await notifyReady('PM-1');
        assert.equal(calls.send.length, 1, `resposta ${String(answer)} não pode reenviar`);
    }
});

test('se o backend voltar a responder 428 depois da confirmação, não há laço de reenvio', async () => {
    const { calls, notifyReady } = setup({ sends: [apiError(428, 'primeira'), apiError(428, 'segunda')], confirm: true });
    await notifyReady('PM-1');

    assert.equal(calls.send.length, 2);
    assert.equal(calls.ask.length, 1);
    assert.deepEqual(calls.results.at(-1), { orderCode: 'PM-1', kind: 'error', text: 'segunda' });
});

test('409 (envio em andamento ou pedido fora de READY) nunca pede confirmação nem reenvia', async () => {
    const { calls, notifyReady } = setup({ sends: [apiError(409, 'O aviso do pedido PM-1 já foi enviado ou está sendo enviado')], confirm: true });
    await notifyReady('PM-1');

    assert.equal(calls.ask.length, 0);
    assert.equal(calls.send.length, 1);
    assert.equal(calls.results[0].kind, 'error');
    assert.match(calls.results[0].text, /já foi enviado ou está sendo enviado/);
});

test('mensagens claras por tipo de falha (com e sem texto do backend)', () => {
    assert.match(describeWhatsAppFailure(apiError(409)).text, /não está pronto ou já há um envio em andamento/);
    assert.equal(describeWhatsAppFailure(apiError(422, 'Pedido X não possui telefone')).text, 'Pedido X não possui telefone');
    assert.match(describeWhatsAppFailure(apiError(422)).text, /telefone válido/);
    assert.equal(describeWhatsAppFailure(apiError(404)).text, 'Pedido não encontrado.');
    assert.match(describeWhatsAppFailure(apiError(400)).text, /erro 400/);
});

test('resultado indeterminado (rede, 500, 502, 504) avisa que a mensagem pode ter sido enviada', () => {
    const network = new Error('Failed to fetch'); // fetch rejeitado: sem status
    for (const error of [network, apiError(500), apiError(502), apiError(504)]) {
        const { kind, text } = describeWhatsAppFailure(error);
        assert.equal(kind, 'error');
        assert.match(text, /pode ter sido enviada/, `status ${error.status}`);
        assert.match(text, /confira com o cliente/i);
    }
});

test('503 (envio desativado neste ambiente): mostra o texto do backend ou um aviso de que nada foi enviado', () => {
    assert.equal(describeWhatsAppFailure(apiError(503, 'O envio de avisos por WhatsApp está desativado neste ambiente.')).text,
        'O envio de avisos por WhatsApp está desativado neste ambiente.');
    const fallback = describeWhatsAppFailure(apiError(503)).text;
    assert.match(fallback, /desativado ou indisponível/);
    assert.match(fallback, /Nada foi enviado/);
});

test('o texto do backend prevalece quando existe (recusa da Meta, registro não gravado)', () => {
    assert.equal(describeWhatsAppFailure(apiError(502, 'O WhatsApp recusou a mensagem.')).text, 'O WhatsApp recusou a mensagem.');
    assert.match(describeWhatsAppFailure(apiError(500, 'foi aceita pelo WhatsApp, mas o registro do envio falhou. Não reenvie')).text, /Não reenvie/);
});

test('sessão expirada ou sem permissão: delega ao handleAuthError e não mostra nada nem pergunta', async () => {
    for (const status of [401, 403]) {
        const { calls, notifyReady } = setup({ sends: [apiError(status)], confirm: true, authHandled: true });
        await notifyReady('PM-1');

        assert.deepEqual(calls.auth, [status]);
        assert.equal(calls.results.length, 0);
        assert.equal(calls.ask.length, 0);
        assert.equal(calls.send.length, 1);
    }
});

test('um clique por pedido por vez; terminado, o botão volta e novo clique é aceito', async () => {
    let release;
    const gate = new Promise((resolve) => { release = resolve; });
    const calls = { send: 0, busy: [] };
    const notifyReady = createReadyNotifier({
        send: async () => { calls.send += 1; await gate; },
        askResendConfirmation: () => false,
        showResult: () => {},
        setBusy: (code, busy) => calls.busy.push([code, busy]),
        handleAuthError: () => false,
    });

    const first = notifyReady('PM-1');
    const second = notifyReady('PM-1'); // clique repetido durante a chamada
    const otherOrder = notifyReady('PM-2'); // outro pedido não é bloqueado
    release();
    await Promise.all([first, second, otherOrder]);

    assert.equal(calls.send, 2);
    assert.deepEqual(calls.busy.filter(([code]) => code === 'PM-1'), [['PM-1', true], ['PM-1', false]]);

    await notifyReady('PM-1');
    assert.equal(calls.send, 3);
});

test('o botão é liberado mesmo quando a chamada falha', async () => {
    const { calls, notifyReady } = setup({ sends: [apiError(502)] });
    await notifyReady('PM-1');

    assert.deepEqual(calls.busy, [['PM-1', true], ['PM-1', false]]);
});

test('o texto da confirmação cita o pedido e manda conferir com o cliente', () => {
    const text = resendConfirmationText('PM-ABC12345');
    assert.match(text, /PM-ABC12345/);
    assert.match(text, /Confira com o cliente/);
    assert.match(text, /de novo mesmo assim\?/);
});
