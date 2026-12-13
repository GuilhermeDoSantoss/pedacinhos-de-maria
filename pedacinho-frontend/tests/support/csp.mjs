/**
 * Verificação estática da Content-Security-Policy declarada no index.html de um frontend.
 * Garante que a política existe, não reabre scripts inline/eval e que todo handler ou estilo inline que o HTML
 * usa está liberado pelo hash exato (senão o navegador o bloqueia em produção sem nenhum erro visível no teste).
 */
import { readFile } from 'node:fs/promises';
import { createHash } from 'node:crypto';
import assert from 'node:assert/strict';

const sha256 = (text) => `'sha256-${createHash('sha256').update(text, 'utf8').digest('base64')}'`;

export async function readCsp(indexUrl) {
    const html = await readFile(indexUrl, 'utf8');
    const metas = [...html.matchAll(/<meta\s+http-equiv="Content-Security-Policy"\s+content="([^"]+)"/gi)];
    assert.equal(metas.length, 1, 'o index.html deve declarar exatamente uma CSP');
    const directives = Object.fromEntries(metas[0][1].split(';').map((d) => d.trim()).filter(Boolean)
        .map((d) => { const [name, ...values] = d.split(/\s+/); return [name, values]; }));
    const head = html.slice(0, html.indexOf('</head>'));
    assert.ok(head.includes('Content-Security-Policy'), 'a CSP precisa estar no <head>, antes dos scripts');
    return { html, directives };
}

export function assertStrictCsp({ html: rawHtml, directives }) {
    const html = rawHtml.replace(/<!--[\s\S]*?-->/g, ''); // comentários não executam nada
    assert.deepEqual(directives['default-src'], ["'none'"]);
    assert.deepEqual(directives['object-src'], ["'none'"]);
    assert.deepEqual(directives['base-uri'], ["'none'"]);
    const scripts = directives['script-src'] ?? [];
    assert.ok(scripts.includes("'self'"));
    for (const forbidden of ["'unsafe-inline'", "'unsafe-eval'", '*', 'data:', 'http:', 'https:']) {
        assert.ok(!scripts.includes(forbidden), `script-src não pode conter ${forbidden}`);
    }
    assert.ok(!(directives['style-src'] ?? []).includes("'unsafe-inline'"), "style-src não pode conter 'unsafe-inline'");

    const handlers = [...html.matchAll(/\son[a-z]+="([^"]*)"/g)].map((m) => m[1]);
    for (const code of handlers) {
        assert.ok(scripts.includes(sha256(code)), `handler inline sem hash na CSP: ${code}`);
    }
    const styles = [...html.matchAll(/\sstyle="([^"]*)"/g)].map((m) => m[1]);
    for (const css of styles) {
        assert.ok((directives['style-src'] ?? []).includes(sha256(css)), `estilo inline sem hash na CSP: ${css}`);
    }
    assert.equal([...html.matchAll(/<script(?![^>]*\bsrc=)[^>]*>/g)].length, 0, 'nenhum <script> inline');
}
