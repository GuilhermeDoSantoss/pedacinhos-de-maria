/**
 * Kitchen Dashboard: fontes do Google sem bloquear a primeira pintura (bug de produção de 17/12/2026, ver tests/support/fonts.mjs).
 * Antes, o @import do css/variables.css deixava a tela vazia até fonts.googleapis.com responder.
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import { assertNonBlockingFonts, assertFontsScriptAppendsOnce } from '../support/fonts.mjs';

const APP = new URL('../../kitchen-dashboard/', import.meta.url);

test('Kitchen Dashboard: nenhum @import, nada externo ou síncrono bloqueando o <head>, fontes por js/fonts.js', async () => {
    const href = await assertNonBlockingFonts(APP);
    // as mesmas famílias e pesos de antes: o visual aprovado não muda
    assert.equal(href, 'https://fonts.googleapis.com/css2?family=Fraunces:opsz,wght@9..144,600;9..144,700&family=Inter:wght@400;500;600;700;800&display=swap');
});

test('Kitchen Dashboard: fonts.js insere a folha das fontes uma única vez', async () => {
    await assertFontsScriptAppendsOnce(APP);
});
