/** CSP do customer-app: estrita, sem script inline, liberando só API/WebSocket do backend e fontes. */
import test from 'node:test';
import assert from 'node:assert/strict';
import { readCsp, assertStrictCsp } from '../../tests/support/csp.mjs';

test('customer-app: CSP estrita e coerente com o HTML', async () => {
    const csp = await readCsp(new URL('../index.html', import.meta.url));
    assertStrictCsp(csp);
    assert.ok(csp.directives['connect-src'].includes('https://pedacinho-de-maria.onrender.com'));
    assert.ok(csp.directives['connect-src'].includes('wss://pedacinho-de-maria.onrender.com'));
});
