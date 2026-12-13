/**
 * Endereços de backend só podem viver no config.js de cada app (lista de hostnames conhecidos). Um "localhost:8080"
 * esquecido em outro módulo faria o navegador de cada cliente tentar a própria máquina em produção.
 */
import { readdir, readFile } from 'node:fs/promises';
import { join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';

async function jsFiles(dir) {
    const out = [];
    for (const entry of await readdir(dir, { withFileTypes: true })) {
        const full = join(dir, entry.name);
        if (entry.isDirectory()) out.push(...await jsFiles(full));
        else if (entry.name.endsWith('.js')) out.push(full);
    }
    return out;
}

export async function hardcodedBackendReferences(jsDirUrl) {
    const root = fileURLToPath(jsDirUrl);
    const offenders = [];
    for (const file of await jsFiles(root)) {
        if (file.endsWith('config.js')) continue;
        const code = (await readFile(file, 'utf8'))
            .replace(/\/\*[\s\S]*?\*\//g, '')       // comentários de bloco
            .replace(/(^|[^:])\/\/.*$/gm, '$1');   // comentários de linha (preserva "http://")
        if (/localhost:\d+|127\.0\.0\.1:\d+|pedacinho-de-maria\.onrender\.com/.test(code)) {
            offenders.push(relative(root, file));
        }
    }
    return offenders;
}
