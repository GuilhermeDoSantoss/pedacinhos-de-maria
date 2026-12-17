/**
 * Bug de produção (17/12/2026): às vezes a Landing ficava em branco e só aparecia depois de um F5.
 *
 * Causa: o css/variables.css começava com @import das fontes do Google Fonts. Um @import numa folha do <head>
 * bloqueia a primeira pintura da página inteira até fonts.googleapis.com responder; com o Google lento ou
 * bloqueado, nada aparecia (medido no Chromium: primeira pintura aos 15 s com o Google respondendo em 15 s).
 * Este teste garante que nenhum recurso de terceiros volte a bloquear a renderização da Landing.
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFile, readdir } from 'node:fs/promises';
import { pathToFileURL } from 'node:url';
import { readCsp } from '../support/csp.mjs';

const LANDING = new URL('../../landing-page/', import.meta.url);
const read = (path) => readFile(new URL(path, LANDING), 'utf8');
const stripComments = (text) => text.replace(/\/\*[\s\S]*?\*\//g, '').replace(/<!--[\s\S]*?-->/g, '');

test('nenhuma folha de estilo da Landing usa @import (bloqueia a renderização até o recurso chegar)', async () => {
    for (const file of await readdir(new URL('css/', LANDING))) {
        const css = stripComments(await read(`css/${file}`));
        assert.equal(/@import\b/i.test(css), false, `css/${file} não pode usar @import`);
    }
});

test('o <head> só bloqueia a pintura com arquivos do próprio site', async () => {
    const html = stripComments(await read('index.html'));
    const head = html.slice(0, html.indexOf('</head>'));
    const blockingStyles = [...head.matchAll(/<link\b[^>]*rel="stylesheet"[^>]*>/gi)].map((m) => m[0]);
    for (const tag of blockingStyles) {
        assert.doesNotMatch(tag, /href="(https?:)?\/\//i, `folha externa bloqueia a primeira pintura: ${tag}`);
    }
    const headScripts = [...head.matchAll(/<script\b[^>]*>/gi)].map((m) => m[0]);
    for (const tag of headScripts) {
        assert.match(tag, /\s(async|defer)\b/, `script no <head> sem async/defer bloqueia a pintura: ${tag}`);
    }
});

test('fontes do Google: carregadas por js/fonts.js, sem bloquear e liberadas pela CSP', async () => {
    const { html, directives } = await readCsp(new URL('index.html', LANDING));
    const clean = stripComments(html);
    const head = clean.slice(0, clean.indexOf('</head>'));
    assert.match(head, /<script src="js\/fonts\.js[^"]*" async><\/script>/);
    assert.ok(directives['style-src'].includes('https://fonts.googleapis.com'));
    assert.ok(directives['font-src'].includes('https://fonts.gstatic.com'));

    const fontsJs = await read('js/fonts.js');
    const href = /'(https:\/\/fonts\.googleapis\.com\/css2\?[^']+)'\s*\+\s*'([^']+)'/.exec(fontsJs);
    assert.ok(href, 'fonts.js declara a URL das fontes');
    assert.match(href[1] + href[2], /family=Fraunces.*family=Inter.*display=swap$/, 'mesmas famílias, com display=swap');
});

test('fonts.js insere a folha das fontes uma única vez', async () => {
    const appended = [];
    const head = { appendChild: (el) => appended.push(el) };
    globalThis.document = {
        head,
        createElement: () => ({}),
        querySelector: (selector) => (appended.some((el) => selector.includes(el.href)) ? appended[0] : null),
    };
    const url = pathToFileURL(new URL('js/fonts.js', LANDING).pathname).href;
    await import(`${url}?a`);
    await import(`${url}?b`);
    assert.equal(appended.length, 1);
    assert.equal(appended[0].rel, 'stylesheet');
    assert.match(appended[0].href, /^https:\/\/fonts\.googleapis\.com\/css2\?family=Fraunces/);
    delete globalThis.document;
});
