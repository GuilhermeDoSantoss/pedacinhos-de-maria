import test from 'node:test';
import assert from 'node:assert/strict';
import { savePendingCheckout, loadPendingCheckout, clearPendingCheckout } from '../js/utils/pendingCheckout.js';

function memoryStorage(initial = {}) {
    const data = { ...initial };
    return {
        getItem: (k) => (k in data ? data[k] : null),
        setItem: (k, v) => { data[k] = String(v); },
        removeItem: (k) => { delete data[k]; },
        dump: () => data,
    };
}

test('guarda e recupera só o código do pedido', () => {
    const storage = memoryStorage();
    assert.equal(savePendingCheckout('AB12-CD', { storage, now: 1000 }), true);
    assert.equal(loadPendingCheckout({ storage, now: 2000 }), 'AB12-CD');
    assert.deepEqual(Object.keys(JSON.parse(Object.values(storage.dump())[0])).sort(), ['orderCode', 'savedAt']);
});

test('expira depois de 3 horas e apaga a entrada vencida', () => {
    const storage = memoryStorage();
    savePendingCheckout('AB12CD', { storage, now: 0 });
    assert.equal(loadPendingCheckout({ storage, now: 3 * 60 * 60 * 1000 + 1 }), null);
    assert.deepEqual(storage.dump(), {});
});

test('rejeita código suspeito e descarta conteúdo corrompido', () => {
    const storage = memoryStorage();
    for (const code of ['<script>', '', null, 'a'.repeat(40)]) assert.equal(savePendingCheckout(code, { storage }), false);
    for (const raw of ['{', '"x"', '{"orderCode":"<b>","savedAt":1}', '{"orderCode":"ABCD","savedAt":"x"}', '{"orderCode":"ABCD","savedAt":99999}']) {
        assert.equal(loadPendingCheckout({ storage: memoryStorage({ 'pedacinho.pendingCheckout.v1': raw }), now: 1000 }), null, raw);
    }
});

test('armazenamento indisponível não quebra o aplicativo', () => {
    const throwing = { getItem() { throw new Error('x'); }, setItem() { throw new Error('x'); }, removeItem() { throw new Error('x'); } };
    assert.equal(savePendingCheckout('ABCD', { storage: throwing }), false);
    assert.equal(loadPendingCheckout({ storage: throwing }), null);
    assert.doesNotThrow(() => clearPendingCheckout({ storage: throwing }));
    assert.equal(savePendingCheckout('ABCD', { storage: null }), false);
});

test('clearPendingCheckout apaga a lembrança', () => {
    const storage = memoryStorage();
    savePendingCheckout('ABCD', { storage });
    clearPendingCheckout({ storage });
    assert.equal(loadPendingCheckout({ storage }), null);
});
