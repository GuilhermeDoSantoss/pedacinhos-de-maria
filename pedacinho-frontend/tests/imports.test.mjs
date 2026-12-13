/**
 * Incidente de 13/12/2026: orderForm.js importava './pixPayment.js', arquivo que não existe (o módulo está em
 * components/). Um import quebrado derruba o grafo inteiro de ES modules: main.js nunca executava e o Customer App
 * ficava em "Carregando cardápio..." para sempre, sem chamar o backend. Este teste resolve cada import/export
 * relativo e cada <script src>/<link href> dos quatro frontends e falha se algum arquivo não existir.
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, readdirSync, statSync, existsSync } from 'node:fs';
import { join, dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('..', import.meta.url));
const APPS = ['customer-app', 'kitchen-dashboard', 'admin', 'landing-page'];

function walk(dir, out = []) {
    for (const entry of readdirSync(dir)) {
        if (entry === 'node_modules' || entry === 'test' || entry === 'tests') continue;
        const path = join(dir, entry);
        if (statSync(path).isDirectory()) walk(path, out);
        else out.push(path);
    }
    return out;
}

function brokenReferences(appDir) {
    const broken = [];
    for (const file of walk(appDir)) {
        const text = readFileSync(file, 'utf8');
        const specs = [];
        if (file.endsWith('.js')) {
            for (const m of text.matchAll(/(?:import|export)\s[^'"]*?from\s*['"](\.{1,2}\/[^'"]+)['"]|import\(\s*['"](\.{1,2}\/[^'"]+)['"]\s*\)|^import\s+['"](\.{1,2}\/[^'"]+)['"]/gm)) {
                specs.push(m[1] ?? m[2] ?? m[3]);
            }
        } else if (file.endsWith('.html')) {
            for (const m of text.matchAll(/<(?:script|link)[^>]+(?:src|href)="([^"#:]+)"/g)) specs.push(m[1]);
        }
        for (const spec of specs) {
            const target = resolve(dirname(file), spec.split('?')[0]);
            if (!existsSync(target)) broken.push(`${file.slice(root.length)} -> ${spec}`);
        }
    }
    return broken;
}

for (const app of APPS) {
    test(`${app}: todo import e todo asset referenciado no HTML existem`, () => {
        assert.deepEqual(brokenReferences(join(root, app)), []);
    });
}
