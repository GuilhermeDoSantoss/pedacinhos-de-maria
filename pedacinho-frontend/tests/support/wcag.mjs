/** Contraste WCAG 2.x entre duas cores #RRGGBB e leitura dos tokens (--nome: #hex) de um CSS. */
import { readFile } from 'node:fs/promises';

const channel = (v) => { const c = v / 255; return c <= 0.03928 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4; };
const luminance = (hex) => {
    const [r, g, b] = [1, 3, 5].map((i) => parseInt(hex.slice(i, i + 2), 16));
    return 0.2126 * channel(r) + 0.7152 * channel(g) + 0.0722 * channel(b);
};
export function ratio(a, b) {
    const [hi, lo] = [luminance(a), luminance(b)].sort((x, y) => y - x);
    return (hi + 0.05) / (lo + 0.05);
}
export async function tokens(url) {
    const css = await readFile(url, 'utf-8');
    return Object.fromEntries([...css.matchAll(/(--[\w-]+):\s*(#[0-9A-Fa-f]{6})\b/g)].map((m) => [m[1], m[2]]));
}
/** pairs: [nome, corDaFrente, corDoFundo, mínimo]. Devolve os que ficaram abaixo do mínimo. */
export const below = (pairs) => pairs.filter(([, fg, bg, min]) => ratio(fg, bg) < min).map(([name, fg, bg, min]) => `${name}: ${ratio(fg, bg).toFixed(2)} < ${min} (${fg} sobre ${bg})`);
