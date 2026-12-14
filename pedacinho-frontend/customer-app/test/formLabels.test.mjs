/**
 * Acessibilidade dos formulários do Customer App: todo campo de entrada tem nome acessível (label for=, aria-label ou
 * aria-labelledby apontando para um elemento que existe). O campo de horário de retirada não tinha nenhum: o leitor
 * de tela anunciava só "editar hora" (violação crítica do axe-core, WCAG 4.1.2).
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';

const html = (await readFile(new URL('../index.html', import.meta.url), 'utf8')).replace(/<!--[\s\S]*?-->/g, '');

test('todo campo de entrada do Customer App tem nome acessível', () => {
    const fields = [...html.matchAll(/<(input|textarea|select)\b([^>]*)>/g)]
        .map((m) => m[2]).filter((attrs) => !/type="(radio|checkbox|hidden)"/.test(attrs));
    assert.ok(fields.length >= 4, `campos encontrados: ${fields.length}`);
    for (const attrs of fields) {
        const id = attrs.match(/\bid="([^"]+)"/)?.[1];
        const labelledBy = attrs.match(/aria-labelledby="([^"]+)"/)?.[1];
        const named = /aria-label="[^"]+"/.test(attrs)
            || (labelledBy && labelledBy.split(/\s+/).every((ref) => html.includes(`id="${ref}"`)))
            || (id && new RegExp(`<label[^>]*for="${id}"`).test(html));
        assert.ok(named, `campo sem nome acessível: ${id ?? attrs.trim().slice(0, 60)}`);
    }
});

test('o horário de retirada é anunciado pelo título e pelo erro da etapa', () => {
    assert.match(html, /<h2 class="step__title" id="pickup-time-title">Horário de retirada<\/h2>/);
    assert.match(html, /id="input-pickup-time"[^>]*aria-labelledby="pickup-time-title"[^>]*aria-describedby="pickup-time-error"/s);
});
