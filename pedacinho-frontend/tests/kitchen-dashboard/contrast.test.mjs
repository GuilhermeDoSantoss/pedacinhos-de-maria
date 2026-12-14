/** V1 — contraste WCAG AA das cores da cozinha (texto 4,5:1; bordas de campo e de estado 3:1). */
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { tokens, below } from '../support/wcag.mjs';

const url = new URL('../../kitchen-dashboard/css/dashboard.css', import.meta.url);

test('Kitchen: textos, selos de tempo, botões de estado e bordas com contraste suficiente', async () => {
    const t = await tokens(url);
    const css = await readFile(url, 'utf-8');
    const alert = css.match(/\.ticket\[data-timer-state="RED"\] \.ticket__timer \{ background: (#[0-9A-F]{6}); color: #fff; \}/)[1];
    assert.ok(css.includes(`background: ${alert}; /* o vermelho de alerta`), 'aviso do quadro usa o mesmo vermelho de alerta');
    const dark = '#10201A';
    const pairs = [
        ['texto no ticket', t['--color-text'], t['--color-surface-elevated'], 4.5],
        ['texto auxiliar no ticket', t['--color-text-muted'], t['--color-surface-elevated'], 4.5],
        ['texto auxiliar na coluna', t['--color-text-muted'], t['--color-surface'], 4.5],
        ['código e preço', t['--color-primary-soft'], t['--color-surface-elevated'], 4.5],
        ['título', t['--color-primary'], t['--color-bg'], 4.5],
        ['selo "no prazo"', dark, t['--color-timer-green'], 4.5],
        ['selo "atenção"', dark, t['--color-timer-yellow'], 4.5],
        ['selo "atrasado" e aviso do quadro', '#FFFFFF', alert, 4.5],
        ['botão iniciar preparo', '#1F1614', t['--color-primary'], 4.5],
        ['botão marcar como pronto', dark, t['--color-preparing'], 4.5],
        ['botão marcar como entregue', dark, t['--color-ready'], 4.5],
        ['selo "Pago online"', dark, t['--color-ready'], 4.5],
        ['borda de atrasado', t['--color-timer-red'], t['--color-surface-elevated'], 3],
        ['borda de atenção', t['--color-timer-yellow'], t['--color-surface-elevated'], 3],
        ['borda dos campos', t['--color-delivered'], t['--color-surface'], 3],
        ['foco', t['--color-primary-soft'], t['--color-surface'], 3],
    ];
    assert.deepEqual(below(pairs), []);
});

test('Kitchen: o selo "Pago online" não é sobrescrito pelo selo neutro (ordem das regras no CSS)', async () => {
    const css = await readFile(url, 'utf-8');
    const paid = css.lastIndexOf('.ticket__badge--paid {');
    const neutral = css.lastIndexOf('.ticket__badge {');
    assert.ok(paid > neutral, '.ticket__badge--paid precisa vir depois da última regra .ticket__badge');
    assert.match(css.slice(paid, paid + 120), /background: var\(--color-ready\); color: #10201a;/i);
});

