/**
 * Acessibilidade (WCAG 1.4.4): nenhum frontend pode impedir o zoom. O Customer App tinha maximum-scale=1, apontado
 * como violação crítica pelo axe-core no E2E. Os campos usam fonte de 16px, então o iOS não aplica zoom automático.
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';

for (const app of ['customer-app', 'kitchen-dashboard', 'admin', 'landing-page']) {
    test(`${app}: viewport não bloqueia o zoom`, async () => {
        const html = await readFile(new URL(`../../${app}/index.html`, import.meta.url), 'utf8');
        const viewport = html.match(/<meta name="viewport" content="([^"]+)"/)?.[1];
        assert.ok(viewport, 'meta viewport presente');
        assert.doesNotMatch(viewport, /maximum-scale\s*=\s*1(\.0)?\b|user-scalable\s*=\s*(no|0)/);
    });
}
