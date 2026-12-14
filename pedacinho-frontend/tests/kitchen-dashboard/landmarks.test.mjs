/**
 * Cada tela do app é uma região principal (landmark "main"). As telas se alternam com a classe .hidden
 * (display: none), então só uma fica na árvore de acessibilidade por vez. Sem isso, o leitor de tela não tem o atalho
 * "ir para o conteúdo principal" e o conteúdo fica fora de qualquer região.
 *
 * A tela que tem um <header> próprio usa o elemento <main>: dentro de <main> o cabeçalho é só o cabeçalho da tela, e
 * não um segundo "banner" da página. As telas de entrada, sem <header>, usam role="main".
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';

const html = await readFile(new URL('../../kitchen-dashboard/index.html', import.meta.url), 'utf8');
const VIEWS = 'auth-gate shift-gate board'.split(' ');
const openingTag = (id) => html.match(new RegExp(`<(?:div|main) id="${id}"[^>]*>`))?.[0];

test('cada tela é uma região principal', () => {
    for (const id of VIEWS) {
        const open = openingTag(id);
        assert.ok(open, `tela #${id} não encontrada`);
        assert.match(open, /^<main\b|role="main"/, `#${id} precisa ser <main> ou ter role="main"`);
    }
});

test('não há outra região principal além das telas, e toda tela fora a inicial começa escondida', () => {
    assert.equal([...html.matchAll(/<main\b|role="main"/g)].length, VIEWS.length);
    assert.equal([...html.matchAll(/<main\b/g)].length, [...html.matchAll(/<\/main>/g)].length, 'todo <main> é fechado');
    for (const id of VIEWS.slice(1)) {
        assert.match(openingTag(id), /class="[^"]*\bhidden\b/, `#${id} deve começar escondida`);
    }
});

test('um <header> só existe dentro de um elemento <main> (senão vira um "banner" dentro de outra região)', () => {
    const headers = [...html.matchAll(/<header\b/g)];
    assert.ok(headers.length > 0);
    for (const header of headers) {
        const before = html.slice(0, header.index);
        assert.ok(before.lastIndexOf('<main') > before.lastIndexOf('</main>'), 'o <header> fica dentro de um <main>');
    }
});
