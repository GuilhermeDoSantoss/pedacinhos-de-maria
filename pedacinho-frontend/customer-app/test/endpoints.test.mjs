/** customer-app: nenhum endereço de backend fixo fora do config.js (o antigo validation.js chamava localhost:8080). */
import test from 'node:test';
import assert from 'node:assert/strict';
import { hardcodedBackendReferences } from '../../tests/support/endpoints.mjs';

test('customer-app: endereços de backend só no config.js', async () => {
    assert.deepEqual(await hardcodedBackendReferences(new URL('../js/', import.meta.url)), []);
});
