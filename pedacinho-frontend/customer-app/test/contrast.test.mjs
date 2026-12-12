/** V1 — contraste WCAG AA das cores do Customer App (texto 4,5:1; bordas de campo e foco 3:1). */
import test from 'node:test';
import assert from 'node:assert/strict';
import { tokens, below } from '../../tests/support/wcag.mjs';

test('Customer: textos, preços, botões, PIX e mensagens com contraste suficiente', async () => {
    const t = await tokens(new URL('../css/variables.css', import.meta.url));
    const white = '#FFFFFF';
    const pairs = [
        ['texto', t['--color-text'], t['--color-bg'], 4.5],
        ['texto auxiliar', t['--color-text-muted'], t['--color-bg'], 4.5],
        ['texto auxiliar em cartão', t['--color-text-muted'], t['--color-surface'], 4.5],
        ['preço em cartão', t['--color-primary'], t['--color-surface'], 4.5],
        ['preço e total sobre o fundo', t['--color-primary'], t['--color-bg'], 4.5],
        ['botão principal', white, t['--color-primary'], 4.5],
        ['botão principal (hover)', white, t['--color-primary-hover'], 4.5],
        ['rótulos e contagem', t['--color-primary-hover'], t['--color-bg'], 4.5],
        ['botão "copiado" e ícone de confirmação', white, t['--color-success'], 4.5],
        ['"Código copiado!"', t['--color-success'], t['--color-bg'], 4.5],
        ['pedido pronto', t['--color-success'], t['--color-success-bg'], 4.5],
        ['mensagem de erro', t['--color-error'], t['--color-error-bg'], 4.5],
        ['selo cancelado', white, t['--color-error'], 4.5],
        ['borda dos campos', t['--color-field-border'], t['--color-surface'], 3],
        ['foco', t['--color-primary'], t['--color-bg'], 3],
    ];
    assert.ok(pairs.every(([, fg, bg]) => fg && bg), 'tokens presentes');
    assert.deepEqual(below(pairs), []);
});
