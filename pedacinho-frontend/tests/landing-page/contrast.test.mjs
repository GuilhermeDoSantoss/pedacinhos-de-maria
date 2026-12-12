/** V1 — contraste WCAG AA dos tokens da Landing (texto 4,5:1). */
import test from 'node:test';
import assert from 'node:assert/strict';
import { tokens, below } from '../support/wcag.mjs';

test('Landing: texto, texto auxiliar e cor da marca legíveis sobre fundo e cartões', async () => {
    const t = await tokens(new URL('../../landing-page/css/style.css', import.meta.url));
    const pairs = [];
    for (const bg of ['--color-bg', '--color-surface', '--color-surface-elevated']) {
        for (const fg of ['--color-text', '--color-text-muted', '--color-primary']) pairs.push([`${fg} em ${bg}`, t[fg], t[bg], 4.5]);
    }
    assert.equal(pairs.length, 9);
    assert.deepEqual(below(pairs), []);
});
