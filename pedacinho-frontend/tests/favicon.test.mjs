/**
 * Ícone da aba (favicon) nos quatro frontends. Cada app é publicado como um Static Site próprio no Render, com a
 * raiz na pasta do app: os arquivos ficam na raiz de cada app e são referenciados por caminho relativo (funciona no
 * Render e no servidor local). favicon.ico existe também porque alguns navegadores e robôs pedem /favicon.ico sem
 * olhar o HTML; sem ele, um 404.
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, existsSync } from 'node:fs';

const APPS = ['landing-page', 'customer-app', 'kitchen-dashboard', 'admin'];
const file = (app, name) => new URL(`../${app}/${name}`, import.meta.url);
const pngSize = (buf) => ({ width: buf.readUInt32BE(16), height: buf.readUInt32BE(20), colorType: buf[25] });

for (const app of APPS) {
    test(`${app}: declara o favicon (ICO, PNG, SVG e ícone do iOS) no <head>`, () => {
        const html = readFileSync(file(app, 'index.html'), 'utf8');
        const head = html.slice(0, html.indexOf('</head>'));
        assert.match(head, /<link rel="icon" href="favicon\.ico" sizes="32x32">/);
        assert.match(head, /<link rel="icon" href="favicon\.png" type="image\/png" sizes="32x32">/);
        assert.match(head, /<link rel="icon" href="favicon\.svg" type="image\/svg\+xml">/);
        assert.match(head, /<link rel="apple-touch-icon" href="apple-touch-icon\.png">/);
        assert.doesNotMatch(head, /rel="(?:apple-touch-)?icon" href="(?:\/|https?:)/, 'caminho relativo, como os demais assets');
    });

    test(`${app}: arquivos do favicon existem com os formatos esperados`, () => {
        for (const name of ['favicon.svg', 'favicon.png', 'favicon.ico', 'apple-touch-icon.png']) {
            assert.ok(existsSync(file(app, name)), name);
        }
        const png = pngSize(readFileSync(file(app, 'favicon.png')));
        assert.deepEqual([png.width, png.height], [32, 32]);
        assert.equal(png.colorType, 6, 'PNG com transparência (RGBA)');
        const apple = pngSize(readFileSync(file(app, 'apple-touch-icon.png')));
        assert.deepEqual([apple.width, apple.height], [180, 180]);
        const ico = readFileSync(file(app, 'favicon.ico'));
        assert.equal(ico.readUInt16LE(2), 1, 'tipo ícone');
        const sizes = Array.from({ length: ico.readUInt16LE(4) }, (_, i) => ico[6 + i * 16]);
        assert.deepEqual(sizes, [16, 32, 48]);
    });

    test(`${app}: favicon.svg é um SVG estático e seguro, igual ao dos outros apps`, () => {
        const svg = readFileSync(file(app, 'favicon.svg'), 'utf8');
        assert.match(svg, /^<svg xmlns="http:\/\/www\.w3\.org\/2000\/svg" viewBox="[\d. ]+">/);
        assert.doesNotMatch(svg, /<script|on[a-z]+=|href=|xlink:|<image|<foreignObject/i, 'sem script nem referência externa');
        assert.equal(svg, readFileSync(file('landing-page', 'favicon.svg'), 'utf8'), 'mesma rosa em todos os apps');
    });
}
