import test from 'node:test';
import assert from 'node:assert/strict';
import { createAvailabilityChecker, AVAILABILITY } from '../js/utils/paymentAvailability.js';

function checkerWith(sequence, options = {}) {
    let clock = 0;
    let calls = 0;
    const checker = createAvailabilityChecker({
        fetchAvailability: async () => {
            calls += 1;
            const step = sequence.length > 1 ? sequence.shift() : sequence[0];
            if (step instanceof Error) throw step;
            return step;
        },
        now: () => clock,
        ...options,
    });
    return { checker, advance: (ms) => { clock += ms; }, calls: () => calls };
}

test('a primeira consulta vai ao backend e a resposta é reaproveitada por 30 segundos', async () => {
    const { checker, advance, calls } = checkerWith([AVAILABILITY.AVAILABLE, AVAILABILITY.UNAVAILABLE]);
    assert.equal(checker.peek(), null);
    assert.equal(await checker.check(), AVAILABILITY.AVAILABLE);
    advance(29_999);
    assert.equal(await checker.check(), AVAILABILITY.AVAILABLE);
    assert.equal(calls(), 1);
    advance(2);
    assert.equal(await checker.check(), AVAILABILITY.UNAVAILABLE);
    assert.equal(calls(), 2);
});

test('consultas simultâneas viram uma só', async () => {
    const { checker, calls } = checkerWith([AVAILABILITY.AVAILABLE]);
    const results = await Promise.all([checker.check(), checker.check(), checker.check()]);
    assert.deepEqual(results, Array(3).fill(AVAILABILITY.AVAILABLE));
    assert.equal(calls(), 1);
});

test('falha ou resposta inesperada vira "unknown" e é lembrada só por 5 segundos', async () => {
    for (const bad of [new Error('rede'), 'talvez', null, undefined, 42, { onlineAvailable: true }]) {
        const { checker, advance, calls } = checkerWith([bad, AVAILABILITY.AVAILABLE]);
        assert.equal(await checker.check(), AVAILABILITY.UNKNOWN, String(bad));
        advance(4_999);
        assert.equal(await checker.check(), AVAILABILITY.UNKNOWN);
        assert.equal(calls(), 1);
        advance(2);
        assert.equal(await checker.check(), AVAILABILITY.AVAILABLE);
        assert.equal(calls(), 2);
    }
});

test('relógio que volta no tempo não prolonga um resultado antigo', async () => {
    const { checker, advance, calls } = checkerWith([AVAILABILITY.AVAILABLE, AVAILABILITY.UNAVAILABLE]);
    advance(100_000);
    await checker.check();
    advance(-90_000);
    assert.equal(checker.peek(), null);
    assert.equal(await checker.check(), AVAILABILITY.UNAVAILABLE);
    assert.equal(calls(), 2);
});

test('depois de uma consulta que terminou, uma nova pode começar sem esperar a anterior', async () => {
    const { checker, advance, calls } = checkerWith([AVAILABILITY.UNAVAILABLE, AVAILABILITY.AVAILABLE]);
    await checker.check();
    advance(31_000);
    await checker.check();
    assert.equal(calls(), 2);
});
