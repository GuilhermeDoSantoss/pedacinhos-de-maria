/** CSP do landing-page: estrita e coerente com os handlers/estilos inline do HTML. */
import test from 'node:test';
import { readCsp, assertStrictCsp } from '../support/csp.mjs';

test('landing-page: CSP estrita, sem script inline e com hash para cada handler/estilo inline', async () => {
    assertStrictCsp(await readCsp(new URL('../../landing-page/index.html', import.meta.url)));
});
