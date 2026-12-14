/**
 * Renderiza cada bloco ```mermaid dos arquivos Markdown num Chromium real e falha se algum tiver erro de sintaxe.
 *
 *   npm i --prefix /tmp/mermaid mermaid@11
 *   MERMAID_DIST=/tmp/mermaid/node_modules/mermaid/dist/mermaid.min.js node scripts/docs/validar-mermaid.mjs README.md
 *
 * Usa o Playwright instalado em e2e/. Com MERMAID_PNG_DIR definido, salva também uma imagem de cada diagrama para
 * revisão visual.
 */
import { readFileSync, mkdirSync } from 'node:fs';
import { createRequire } from 'node:module';
import { join } from 'node:path';

const require = createRequire(new URL('../../e2e/package.json', import.meta.url));
const { chromium } = require('playwright');

const dist = process.env.MERMAID_DIST;
if (!dist) {
    console.error('defina MERMAID_DIST com o caminho de mermaid/dist/mermaid.min.js');
    process.exit(2);
}
const files = process.argv.slice(2);
if (files.length === 0) files.push('README.md');

const blocks = [];
for (const file of files) {
    const lines = readFileSync(file, 'utf8').split('\n');
    let start = -1;
    lines.forEach((line, i) => {
        if (start < 0 && line.trim() === '```mermaid') start = i;
        else if (start >= 0 && line.trim() === '```') {
            blocks.push({ file, line: start + 1, code: lines.slice(start + 1, i).join('\n') });
            start = -1;
        }
    });
}

const pngDir = process.env.MERMAID_PNG_DIR;
if (pngDir) mkdirSync(pngDir, { recursive: true });

const browser = await chromium.launch();
const page = await browser.newPage({ viewport: { width: 1400, height: 900 } });
await page.setContent('<!DOCTYPE html><html><body><div id="out"></div></body></html>');
await page.addScriptTag({ path: dist });
await page.evaluate(() => window.mermaid.initialize({ startOnLoad: false, securityLevel: 'strict' }));

let failures = 0;
for (const [i, block] of blocks.entries()) {
    const result = await page.evaluate(async ({ code, id }) => {
        try {
            const { svg } = await window.mermaid.render(id, code);
            document.querySelector('#out').innerHTML = svg;
            return { ok: true };
        } catch (err) {
            return { ok: false, error: String(err?.message ?? err).split('\n').slice(0, 4).join(' ') };
        }
    }, { code: block.code, id: `d${i}` });
    const label = `${block.file}:${block.line}`;
    if (result.ok) {
        console.log(`ok   ${label}`);
        if (pngDir) await page.locator('#out svg').screenshot({ path: join(pngDir, `diagrama-${String(i + 1).padStart(2, '0')}.png`) });
    } else {
        failures += 1;
        console.log(`ERRO ${label}: ${result.error}`);
    }
}
await browser.close();
console.log(`${blocks.length} diagramas, ${failures} com erro`);
process.exit(blocks.length === 0 || failures > 0 ? 1 : 0);
