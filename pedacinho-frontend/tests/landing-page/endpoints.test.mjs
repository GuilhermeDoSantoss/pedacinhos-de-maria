/** landing-page: nenhum endereço de backend fixo fora do config.js. */
import test from 'node:test';
import assert from 'node:assert/strict';
import { hardcodedBackendReferences } from '../support/endpoints.mjs';

test('landing-page: endereços de backend só no config.js', async () => {
    assert.deepEqual(await hardcodedBackendReferences(new URL('../../landing-page/js/', import.meta.url)), []);
});
