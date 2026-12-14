/**
 * Verifica o README (ou outros .md passados como argumento) sem dependências externas:
 *
 *  - links e imagens relativos apontam para arquivos que existem no repositório;
 *  - âncoras internas (#secao) correspondem a títulos do próprio arquivo, com a regra de slug do GitHub;
 *  - nenhum segredo com formato conhecido (URI do MongoDB com senha, chave AWS, chave privada, JWT, token do GitHub);
 *  - nenhum e-mail fora dos domínios de exemplo e nenhum telefone celular brasileiro completo;
 *  - nenhum arquivo referenciado com mais de 15 MB.
 *
 *   node scripts/docs/verificar-readme.mjs [arquivo.md ...]
 */
import { existsSync, readFileSync, statSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..');
const files = process.argv.slice(2).length ? process.argv.slice(2) : ['README.md'];
const EXAMPLE_EMAIL_DOMAINS = ['exemplo.test', 'example.com', 'exemplo.com'];
const MAX_BYTES = 15 * 1024 * 1024;

const SECRET_PATTERNS = [
    ['URI do MongoDB com usuário e senha', /mongodb(\+srv)?:\/\/[^\s/:@]+:[^\s/@]+@/],
    ['chave de acesso AWS', /\bAKIA[0-9A-Z]{16}\b/],
    ['chave privada', /-----BEGIN [A-Z ]*PRIVATE KEY-----/],
    ['JWT', /\beyJ[A-Za-z0-9_-]{10,}\.eyJ[A-Za-z0-9_-]{10,}\./],
    ['token do GitHub', /\bgh[pousr]_[A-Za-z0-9]{30,}\b/],
    ['token do Slack', /\bxox[baprs]-[A-Za-z0-9-]{10,}/],
];

/** Slug de título como o GitHub gera: minúsculas, sem pontuação, espaços viram hífens, acentos mantidos. */
export function githubSlug(heading) {
    return heading
        .trim()
        .toLowerCase()
        .replace(/<[^>]+>/g, '')
        .replace(/`/g, '')
        .replace(/[^\p{L}\p{M}\p{N}\s_-]/gu, '')
        .replace(/\s/g, '-');
}

function headingSlugs(text) {
    const seen = new Map();
    const slugs = new Set();
    let inFence = false;
    for (const line of text.split('\n')) {
        if (/^\s*```/.test(line)) inFence = !inFence;
        if (inFence) continue;
        const m = /^(#{1,6})\s+(.*)$/.exec(line);
        if (!m) continue;
        const base = githubSlug(m[2]);
        const n = seen.get(base) ?? 0;
        seen.set(base, n + 1);
        slugs.add(n === 0 ? base : `${base}-${n}`);
    }
    return slugs;
}

function references(text) {
    const refs = [];
    const withoutFences = text.replace(/```[\s\S]*?```/g, (block) => block.replace(/[^\n]/g, ' '));
    const lineOf = (index) => withoutFences.slice(0, index).split('\n').length;
    for (const m of withoutFences.matchAll(/!?\[[^\]]*\]\(([^)\s]+)(?:\s+"[^"]*")?\)/g)) refs.push({ target: m[1], line: lineOf(m.index) });
    for (const m of withoutFences.matchAll(/<(?:img|a|source|video)\b[^>]*?\b(?:src|href)="([^"]+)"/g)) refs.push({ target: m[1], line: lineOf(m.index) });
    return refs;
}

const problems = [];
let checked = 0;
for (const file of files) {
    const path = resolve(root, file);
    const text = readFileSync(path, 'utf8');
    const slugs = headingSlugs(text);
    for (const { target, line } of references(text)) {
        checked += 1;
        if (/^(https?:|mailto:)/.test(target)) continue;
        if (target.startsWith('#')) {
            const anchor = decodeURIComponent(target.slice(1));
            if (!slugs.has(anchor)) problems.push(`${file}:${line} âncora sem título correspondente: ${target}`);
            continue;
        }
        const relative = decodeURIComponent(target.split('#')[0].split('?')[0]);
        const resolved = join(dirname(path), relative);
        if (!existsSync(resolved)) {
            problems.push(`${file}:${line} arquivo não encontrado: ${target}`);
        } else if (statSync(resolved).isFile() && statSync(resolved).size > MAX_BYTES) {
            problems.push(`${file}:${line} arquivo maior que 15 MB: ${target}`);
        }
    }
    text.split('\n').forEach((content, i) => {
        for (const [label, pattern] of SECRET_PATTERNS) {
            if (pattern.test(content)) problems.push(`${file}:${i + 1} possível segredo (${label})`);
        }
        for (const m of content.matchAll(/\b[A-Za-z0-9._%+-]+@([A-Za-z0-9.-]+\.[A-Za-z]{2,})\b/g)) {
            if (!EXAMPLE_EMAIL_DOMAINS.includes(m[1].toLowerCase())) problems.push(`${file}:${i + 1} e-mail fora dos domínios de exemplo: ${m[0]}`);
        }
        if (/\(?\b\d{2}\)?\s?9\d{4}-?\d{4}\b/.test(content)) problems.push(`${file}:${i + 1} parece um telefone celular completo`);
    });
}

for (const p of problems) console.log(`ERRO ${p}`);
console.log(`${files.length} arquivo(s), ${checked} referência(s) verificadas, ${problems.length} problema(s)`);
process.exit(problems.length ? 1 : 0);
