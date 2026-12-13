/** CSP do kitchen-dashboard: estrita e coerente com os handlers/estilos inline do HTML. */
import test from 'node:test';
import { readCsp, assertStrictCsp } from '../support/csp.mjs';

test('kitchen-dashboard: CSP estrita, sem script inline e com hash para cada handler/estilo inline', async () => {
    assertStrictCsp(await readCsp(new URL('../../kitchen-dashboard/index.html', import.meta.url)));
});
