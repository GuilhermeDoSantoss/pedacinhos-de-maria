/**
 * Primeira pintura sem depender de terceiros (bug de produção de 17/12/2026).
 *
 * Um @import numa folha do <head>, uma <link rel="stylesheet"> externa ou um <script> síncrono no <head> fazem o
 * navegador esperar o recurso antes de pintar qualquer coisa. Com o Google Fonts no @import do variables.css, cada
 * frontend ficava em branco até fonts.googleapis.com responder (medido no Chromium: 15 s com o Google em 15 s).
 * As fontes agora vêm de js/fonts.js (script clássico com async), que insere a folha sem bloquear a renderização.
 */
import assert from 'node:assert/strict';
import { readFile, readdir } from 'node:fs/promises';
import { pathToFileURL } from 'node:url';
import { readCsp } from './csp.mjs';

const stripComments = (text) => text.replace(/\/\*[\s\S]*?\*\//g, '').replace(/<!--[\s\S]*?-->/g, '');

/** appDir: URL da pasta do frontend (terminada em /). */
export async function assertNonBlockingFonts(appDir) {
    const read = (path) => readFile(new URL(path, appDir), 'utf8');

    for (const file of await readdir(new URL('css/', appDir))) {
        const css = stripComments(await read(`css/${file}`));
        assert.equal(/@import\b/i.test(css), false, `css/${file} não pode usar @import (bloqueia a primeira pintura)`);
    }

    const { html, directives } = await readCsp(new URL('index.html', appDir));
    const clean = stripComments(html);
    const head = clean.slice(0, clean.indexOf('</head>'));
    for (const [tag] of head.matchAll(/<link\b[^>]*rel="stylesheet"[^>]*>/gi)) {
        assert.doesNotMatch(tag, /href="(https?:)?\/\//i, `folha externa no <head> bloqueia a primeira pintura: ${tag}`);
    }
    for (const [tag] of head.matchAll(/<script\b[^>]*>/gi)) {
        assert.match(tag, /\s(async|defer)\b|type="module"/, `script síncrono no <head> bloqueia a primeira pintura: ${tag}`);
    }
    assert.match(head, /<script src="js\/fonts\.js\?v=\d{8}" async><\/script>/, 'fonts.js carregado com async no <head>');
    assert.ok(directives['style-src'].includes('https://fonts.googleapis.com'), 'CSP libera a folha das fontes');
    assert.ok(directives['font-src'].includes('https://fonts.gstatic.com'), 'CSP libera os arquivos das fontes');

    const source = await read('js/fonts.js');
    const parts = /'(https:\/\/fonts\.googleapis\.com\/css2\?[^']+)'\s*\+\s*'([^']+)'/.exec(source);
    assert.ok(parts, 'fonts.js declara a URL das fontes');
    const href = parts[1] + parts[2];
    assert.match(href, /family=Fraunces.*&family=Inter.*&display=swap$/, 'Fraunces e Inter, com display=swap');
    return href;
}

/** Executa o fonts.js REAL duas vezes num documento mínimo: insere a folha uma única vez. */
export async function assertFontsScriptAppendsOnce(appDir) {
    const appended = [];
    const previous = globalThis.document;
    globalThis.document = {
        head: { appendChild: (el) => appended.push(el) },
        createElement: () => ({}),
        querySelector: (selector) => (appended.some((el) => selector.includes(el.href)) ? appended[0] : null),
    };
    try {
        const url = pathToFileURL(new URL('js/fonts.js', appDir).pathname).href;
        await import(`${url}?a`);
        await import(`${url}?b`);
    } finally {
        if (previous === undefined) delete globalThis.document; else globalThis.document = previous;
    }
    assert.equal(appended.length, 1);
    assert.equal(appended[0].rel, 'stylesheet');
    assert.match(appended[0].href, /^https:\/\/fonts\.googleapis\.com\/css2\?family=Fraunces/);
}
