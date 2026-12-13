/** CSP do admin: estrita e coerente com os handlers/estilos inline do HTML. */
import test from 'node:test';
import { readCsp, assertStrictCsp } from '../support/csp.mjs';

test('admin: CSP estrita, sem script inline e com hash para cada handler/estilo inline', async () => {
    assertStrictCsp(await readCsp(new URL('../../admin/index.html', import.meta.url)));
});
