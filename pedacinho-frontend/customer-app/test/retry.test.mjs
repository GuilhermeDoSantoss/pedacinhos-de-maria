/** Novas tentativas limitadas: nunca infinitas, só para erros transitórios. */
import test from 'node:test';
import assert from 'node:assert/strict';
import { withRetry } from '../js/utils/retry.js';

const transient = () => Object.assign(new Error('temporário'), { retryable: true });
const noSleep = async () => {};

test('repete erros transitórios até dar certo', async () => {
    let calls = 0;
    const retries = [];
    const result = await withRetry(async () => { calls++; if (calls < 3) throw transient(); return 'ok'; },
        { delaysMs: [10, 20, 30], sleep: noSleep, onRetry: (r) => retries.push(r.delayMs) });
    assert.equal(result, 'ok');
    assert.equal(calls, 3);
    assert.deepEqual(retries, [10, 20]);
});

test('para depois do número máximo de tentativas e devolve o último erro', async () => {
    let calls = 0;
    await assert.rejects(withRetry(async () => { calls++; throw transient(); }, { delaysMs: [1, 1, 1], sleep: noSleep }), /temporário/);
    assert.equal(calls, 4, '1 tentativa + 3 repetições, nunca mais');
});

test('erro não transitório sobe na hora, sem repetir', async () => {
    let calls = 0;
    await assert.rejects(withRetry(async () => { calls++; throw new Error('definitivo'); }, { delaysMs: [1, 1], sleep: noSleep }), /definitivo/);
    assert.equal(calls, 1);
});
