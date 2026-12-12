/** V1 — contraste WCAG AA das cores do Admin (texto 4,5:1; bordas de campo e foco 3:1). */
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { tokens, below } from '../support/wcag.mjs';

const url = new URL('../../admin/css/admin.css', import.meta.url);

test('Admin: textos, selos de estado, botões e bordas com contraste suficiente', async () => {
    const t = await tokens(url);
    const css = await readFile(url, 'utf-8');
    const rejected = css.match(/\.status-badge--rejected \{ background: (#[0-9A-F]{6}); color: #fff; \}/)[1];
    const field = css.match(/\.form-group input \{ border-color: (#[0-9A-F]{6});/)[1];
    const pairs = [
        ['texto no cartão', t['--color-text'], t['--color-surface'], 4.5],
        ['texto auxiliar no cartão', t['--color-text-muted'], t['--color-surface'], 4.5],
        ['título', t['--color-primary'], t['--color-bg'], 4.5],
        ['selo pendente', '#1F1310', t['--color-pending'], 4.5],
        ['selo aprovado', '#1F1310', t['--color-approved'], 4.5],
        ['selo rejeitado', '#FFFFFF', rejected, 4.5],
        ['botão aprovar', '#10201A', t['--color-approved'], 4.5],
        ['botão rejeitar', '#FF9A8C', t['--color-surface'], 4.5],
        ['filtro ativo', '#2A1512', t['--color-primary'], 4.5],
        ['responsável', t['--color-pending'], t['--color-bg'], 4.5],
        ['borda dos campos', field, t['--color-surface'], 3],
        ['foco', t['--color-primary-soft'], t['--color-surface'], 3],
    ];
    assert.deepEqual(below(pairs), []);
});
