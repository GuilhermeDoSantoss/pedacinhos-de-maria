/**
 * Frontends reais em Chromium headless contra o backend real (E2E local):
 * - fluxo completo do cliente no celular até o PIX Copia e Cola, sem redirecionamento, com prevenção de duplo envio;
 * - cozinha no desktop: recebe o pedido pago via WebSocket, prepara, marca READY e dispara o aviso de WhatsApp;
 * - reconexão do WebSocket, sessão JWT vencida, erro HTTP no envio do pedido;
 * - responsividade (celular, tablet, desktop), CSP, imagens e acessibilidade (axe-core) dos quatro frontends.
 */
import { describe, it, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
import { mkdirSync } from 'node:fs';
import { join } from 'node:path';
import { chromium } from 'playwright';
import { postWebhook, waitFor } from '../lib/api.mjs';
import { artifactsDir, SECRETS, CATALOG } from '../lib/stack.mjs';

const require = createRequire(import.meta.url);
const AXE_SOURCE = require('fs').readFileSync(require.resolve('axe-core/axe.min.js'), 'utf8');
const FRONT = 'http://localhost:5500';
const VIEWPORTS = { celular: { width: 360, height: 740 }, tablet: { width: 768, height: 1024 }, desktop: { width: 1366, height: 768 } };
const APPS = { 'customer-app': 'Customer App', 'kitchen-dashboard': 'Kitchen Dashboard', admin: 'Admin', 'landing-page': 'Landing' };

/** Fuso Etc/GMT±N em que agora são ~12h: o horário de retirada do app (validado no aparelho) fica dentro da janela. */
function noonTimezone() {
    const offset = ((12 - new Date().getUTCHours() + 36) % 24) - 12; // horas a somar ao UTC, em [-12, 11]
    if (offset === 0) return 'Etc/UTC';
    return offset > 0 ? `Etc/GMT-${offset}` : `Etc/GMT+${-offset}`;
}

function watch(page) {
    const issues = { csp: [], errors: [], failedAssets: [] };
    page.on('console', (m) => {
        const t = m.text();
        if (/Content Security Policy/i.test(t)) issues.csp.push(t.slice(0, 200));
        else if (m.type() === 'error' && !/Failed to load resource/.test(t)) issues.errors.push(t.slice(0, 200));
    });
    page.on('response', (r) => {
        if (r.status() >= 400 && /\.(png|jpe?g|webp|avif|svg|css|js)(\?|$)/.test(r.url())) issues.failedAssets.push(`${r.status()} ${r.url()}`);
    });
    return issues;
}

async function shot(page, name) {
    mkdirSync(join(artifactsDir, 'screenshots'), { recursive: true });
    await page.screenshot({ path: join(artifactsDir, 'screenshots', `${name}.png`), fullPage: true }).catch(() => {});
}

async function kitchenLogin(page) {
    await page.goto(`${FRONT}/kitchen-dashboard/index.html`);
    await page.waitForSelector('#login-email:not([disabled])');
    await page.fill('#login-email', SECRETS.ownerEmail);
    await page.fill('#login-password', SECRETS.ownerPassword);
    await page.click('#login-submit');
    await page.waitForSelector('#start-shift-button', { state: 'visible' });
    await page.click('#start-shift-button');
    await page.waitForSelector('#board', { state: 'visible' });
}

/** Violações críticas ou sérias do axe-core na tela ATUAL (o axe é injetado pelo Playwright, fora da CSP da página). */
async function severeA11y(page) {
    await page.waitForTimeout(300);
    await page.evaluate(AXE_SOURCE);
    const result = await page.evaluate(async () => window.axe.run(document, { resultTypes: ['violations'] }));
    return result.violations.filter((v) => ['critical', 'serious'].includes(v.impact))
        .map((v) => `${v.impact} ${v.id}: ${v.nodes.slice(0, 2).map((n) => n.target.join(' ')).join(' | ')}`);
}

/** Foca o controle e aciona pelo teclado; exige que ele seja focável e mostre indicador de foco (nele ou no rótulo). */
async function keyboardActivate(page, selector, key) {
    const target = page.locator(selector).first();
    await target.focus();
    const state = await target.evaluate((el) => {
        const visible = (node) => {
            if (!node) return false;
            const style = getComputedStyle(node);
            return (style.outlineStyle !== 'none' && parseFloat(style.outlineWidth) > 0) || style.boxShadow !== 'none';
        };
        return { focused: document.activeElement === el, indicator: visible(el) || visible(el.closest('label')) };
    });
    assert.ok(state.focused, `${selector} não recebe foco pelo teclado`);
    assert.ok(state.indicator, `${selector} sem indicador de foco visível`);
    await page.keyboard.press(key);
}

/** Escolhe uma opção como a pessoa faz: tocando no rótulo (o rádio fica visualmente oculto atrás do cartão). */
async function choose(page, name, value) {
    await page.locator(`label:has(input[name="${name}"][value="${value}"])`).click();
    assert.ok(await page.isChecked(`input[name="${name}"][value="${value}"]`), `${name}=${value}`);
}

/** Percorre o formulário do Customer App até o envio. Devolve o nome usado. */
async function fillCustomerOrder(page, name, { counterMethod = null } = {}) {
    await page.goto(`${FRONT}/customer-app/index.html`);
    await page.locator('.meal-card').first().click();
    // Prato que exige acompanhamento vai direto à escolha do acompanhamento; os demais passam pela confirmação.
    await page.waitForSelector('#step-side-dish:not(.hidden), #step-confirm-meal:not(.hidden)');
    if (await page.isVisible('#confirm-meal-continue')) await page.click('#confirm-meal-continue');
    await page.locator('.side-dish-card').first().click();
    await page.click('#side-dish-continue');
    await page.click('#extras-continue');
    await page.locator('.drink-card').first().click();
    await waitFor(async () => /40,40/.test(await page.textContent('#drinks-estimated-total')), { timeoutMs: 5000, label: 'total R$ 40,40' });
    await page.click('#drinks-continue');
    await page.fill('#input-customer-name', name);
    await page.click('#name-continue');
    await page.fill('#input-pickup-time', '15:15');
    await page.click('#pickup-time-continue');
    await choose(page, 'order-type', 'TAKEAWAY');
    await page.click('#order-type-continue');
    await page.fill('#input-phone-number', '21987654321');
    await page.locator('label[for="input-whatsapp-consent"]').click();
    assert.ok(await page.isChecked('#input-whatsapp-consent'), 'consentimento marcado');
    await page.click('#phone-continue');
    await choose(page, 'disposable-cutlery', 'no');
    await page.click('#cutlery-continue');
    if (counterMethod) {
        // Balcão: escolhe a forma presencial e continua.
        await page.click('#payment-mode-counter');
        await page.waitForSelector('#payment-counter-view:not(.hidden)');
        assert.deepEqual(await page.locator('input[name="payment-method"]').evaluateAll((els) => els.map((e) => e.value)),
            ['CASH', 'PIX', 'CREDIT_CARD', 'DEBIT_CARD'], 'as quatro formas presenciais');
        await choose(page, 'payment-method', counterMethod);
        await page.click('#payment-continue');
    } else {
        await page.click('#payment-mode-online'); // PIX online avança sozinho; o "Continuar" só aparece no balcão
        if (await page.isVisible('#payment-continue')) await page.click('#payment-continue');
    }
    await page.waitForSelector('#notes-submit', { state: 'visible' });
}

export function registerBrowser(ctx) {
    describe('Frontends em navegador (E2E local)', () => {
        let browser;

        before(async () => { browser = await chromium.launch(); });
        after(async () => { await browser?.close(); });

        it('cliente no celular: pedido completo até o PIX Copia e Cola, sem redirecionamento e sem duplo envio', async () => {
            const context = await browser.newContext({ viewport: VIEWPORTS.celular, timezoneId: noonTimezone(), locale: 'pt-BR' });
            const page = await context.newPage();
            const issues = watch(page);
            const name = `Navegador ${Date.now()}`;
            try {
                await fillCustomerOrder(page, name);
                const before = page.url();
                // Duplo toque. O segundo toque pode chegar depois de o app já ter bloqueado o botão; aí ele não tem como
                // clicar, e sem um limite curto esperaria os 30 s padrão do Playwright antes de desistir.
                await Promise.all([page.click('#notes-submit'), page.click('#notes-submit', { timeout: 2_000 }).catch(() => {})]);
                await page.waitForSelector('.pix__code', { timeout: 20_000 });
                const copyPaste = (await page.textContent('.pix__code')).trim();
                assert.ok(copyPaste.startsWith('000201'), 'PIX Copia e Cola exibido');
                assert.equal(page.url(), before, 'sem redirecionamento');
                const orders = await ctx.db.collection('orders').find({ customerName: name }).toArray();
                assert.equal(orders.length, 1, 'duplo toque não cria dois pedidos');
                const payment = await ctx.db.collection('payments').findOne({ order_code: orders[0].order_code });
                assert.equal(copyPaste, ctx.openpix.chargeFor(payment.payment_id).brCode);
                assert.deepEqual(issues.csp, []);
                ctx.browserOrder = { page, context, code: orders[0].order_code, paymentId: payment.payment_id, name, issues };
            } catch (err) {
                await shot(page, 'cliente-fluxo');
                throw err;
            }
        });

        it('cozinha no desktop recebe o pedido pago pelo WebSocket, prepara, marca READY e avisa por WhatsApp', async () => {
            const { code, paymentId, page: customer, name } = ctx.browserOrder;
            const context = await browser.newContext({ viewport: VIEWPORTS.desktop, locale: 'pt-BR' });
            const page = await context.newPage();
            const issues = watch(page);
            const sockets = [];
            // Proxy transparente do WebSocket real: permite derrubar a conexão no teste de reconexão.
            await page.routeWebSocket(/\/ws$/, (ws) => {
                ws.connectToServer();
                sockets.push(ws);
            });
            try {
                await kitchenLogin(page);
                const ticket = page.locator(`[data-order-code="${code}"]`);
                assert.equal(await ticket.count(), 0, 'pedido não pago não aparece');

                ctx.openpix.setStatus(paymentId, 'COMPLETED');
                assert.equal(await postWebhook(ctx.webhook.url, ctx.openpix.webhook('OPENPIX:CHARGE_COMPLETED', paymentId)), 200);
                await ticket.waitFor({ timeout: 20_000 });
                assert.match(await ticket.textContent(), new RegExp(name.split(' ')[0]));
                assert.match(await ticket.textContent(), /Pago online · PIX/, 'ticket de pedido online diz que já está pago');

                await customer.waitForFunction(() => !document.querySelector('.pix__code') || document.querySelector('#step-confirmation:not(.hidden)'), null, { timeout: 30_000 });
                assert.deepEqual(ctx.browserOrder.issues.csp, [], 'cliente: nenhuma violação de CSP do cardápio à confirmação');
                assert.deepEqual(ctx.browserOrder.issues.errors, [], 'cliente: nenhum erro de console');

                await ticket.locator('.ticket__action').click(); // Iniciar preparo
                await page.locator('#column-preparing').locator(`[data-order-code="${code}"]`).waitFor({ timeout: 10_000 });
                await page.locator(`[data-order-code="${code}"] .ticket__action`).click(); // Marcar como pronto
                await page.locator('#column-ready').locator(`[data-order-code="${code}"]`).waitFor({ timeout: 10_000 });

                const before = ctx.meta.messages.length;
                await page.locator(`[data-order-code="${code}"] [data-role="notify-button"]`).click();
                await waitFor(async () => ctx.meta.messages.length === before + 1, { timeoutMs: 10_000, label: 'mensagem na Meta simulada' });
                assert.equal(ctx.meta.messages.at(-1).body.to, '+5521987654321');
                assert.deepEqual(issues.csp, []);
                ctx.kitchenPage = { page, context, sockets };
            } catch (err) {
                await shot(page, 'cozinha-fluxo');
                await shot(customer, 'cliente-apos-pagamento');
                throw err;
            } finally {
                await ctx.browserOrder.context.close();
            }
        });

        it('balcão no navegador: cliente escolhe débito, confirma e o ticket aparece na cozinha como "Cobrar no balcão"', async () => {
            const { page: kitchenPage } = ctx.kitchenPage;
            const context = await browser.newContext({ viewport: VIEWPORTS.celular, timezoneId: noonTimezone(), locale: 'pt-BR' });
            const page = await context.newPage();
            const issues = watch(page);
            const name = `Balcao ${Date.now()}`;
            try {
                // O modo online é a ÚNICA opção online e é só PIX; não há cartão online.
                await fillCustomerOrder(page, name, { counterMethod: 'DEBIT_CARD' });
                const url = page.url();
                await page.click('#notes-submit');
                await page.waitForSelector('#step-confirmation:not(.hidden)', { timeout: 20_000 });
                assert.equal(await page.locator('.pix__code').count(), 0, 'balcão não mostra PIX Copia e Cola');
                assert.equal(page.url(), url, 'sem redirecionamento');

                const order = await ctx.db.collection('orders').findOne({ customerName: name });
                assert.equal(order.status, 'RECEIVED');
                assert.equal(order.paymentMode, 'AT_COUNTER');
                assert.equal(order.paymentMethod, 'DEBIT_CARD');
                assert.equal(await ctx.db.collection('payments').countDocuments({ order_code: order.order_code }), 0);

                const ticket = kitchenPage.locator(`[data-order-code="${order.order_code}"]`);
                await ticket.waitFor({ timeout: 10_000 });
                assert.match(await ticket.textContent(), /Cobrar no balcão · Débito/);
                assert.doesNotMatch(await ticket.textContent(), /Pago online/);
                assert.deepEqual(issues.csp, []);
            } catch (err) {
                await shot(page, 'cliente-balcao');
                await shot(kitchenPage, 'cozinha-balcao');
                throw err;
            } finally {
                await context.close();
            }
        });

        it('acessibilidade: pedido de balcão feito SÓ com o teclado, com foco visível e sem violações sérias nas etapas', async () => {
            // Sem animações: o axe mede contraste no estado final, não no meio de uma transição.
            const context = await browser.newContext({ viewport: VIEWPORTS.desktop, timezoneId: noonTimezone(), locale: 'pt-BR', reducedMotion: 'reduce' });
            const page = await context.newPage();
            const name = `Teclado ${Date.now()}`;
            const severe = {};
            try {
                await page.goto(`${FRONT}/customer-app/index.html`);
                await page.locator('.meal-card').first().waitFor();
                await page.keyboard.press('Tab'); // entra no modo teclado (foco visível)
                await keyboardActivate(page, '.meal-card', 'Enter');
                await page.waitForSelector('#step-side-dish:not(.hidden), #step-confirm-meal:not(.hidden)');
                if (await page.isVisible('#confirm-meal-continue')) await keyboardActivate(page, '#confirm-meal-continue', 'Enter');
                await page.locator('.side-dish-card').first().waitFor();
                await keyboardActivate(page, '.side-dish-card', 'Enter');
                await keyboardActivate(page, '#side-dish-continue', 'Enter');
                await keyboardActivate(page, '#extras-continue', 'Enter');
                await page.locator('.drink-card').first().waitFor();
                await keyboardActivate(page, '.drink-card input', 'Space');
                await keyboardActivate(page, '#drinks-continue', 'Enter');
                await page.focus('#input-customer-name');
                await page.keyboard.type(name);
                await keyboardActivate(page, '#name-continue', 'Enter');
                await page.waitForSelector('#step-pickup-time:not(.hidden)');
                severe.horario = await severeA11y(page);
                await page.focus('#input-pickup-time');
                await page.keyboard.type('1515');
                assert.equal(await page.inputValue('#input-pickup-time'), '15:15');
                await keyboardActivate(page, '#pickup-time-continue', 'Enter');
                severe.tipo = await severeA11y(page);
                await keyboardActivate(page, 'input[name="order-type"][value="DINE_IN"]', 'Space');
                await keyboardActivate(page, '#order-type-continue', 'Enter');
                await page.waitForSelector('#step-payment:not(.hidden)');
                severe.pagamento = await severeA11y(page);
                await keyboardActivate(page, '#payment-mode-counter', 'Enter');
                await page.waitForSelector('#payment-counter-view:not(.hidden)');
                severe.balcao = await severeA11y(page);
                await keyboardActivate(page, 'input[name="payment-method"][value="CASH"]', 'Space');
                await keyboardActivate(page, '#payment-continue', 'Enter');
                await page.waitForSelector('#notes-submit', { state: 'visible' });
                severe.observacoes = await severeA11y(page);
                await keyboardActivate(page, '#notes-submit', 'Enter');
                await page.waitForSelector('#step-confirmation:not(.hidden)', { timeout: 20_000 });
                severe.confirmacao = await severeA11y(page);

                const order = await ctx.db.collection('orders').findOne({ customerName: name });
                assert.equal(order.status, 'RECEIVED');
                assert.equal(order.paymentMethod, 'CASH');
                assert.deepEqual(severe, { horario: [], tipo: [], pagamento: [], balcao: [], observacoes: [], confirmacao: [] });

                // Quadro da cozinha com tickets (inclui os selos "Pago online" e "Cobrar no balcão").
                assert.deepEqual(await severeA11y(ctx.kitchenPage.page), [], 'quadro da cozinha');
            } catch (err) {
                await shot(page, 'cliente-teclado');
                throw err;
            } finally {
                await context.close();
            }
        });

        it('cozinha: queda do WebSocket mostra o aviso de reconexão e se recupera sozinha', async () => {
            const { page, sockets } = ctx.kitchenPage;
            try {
                const opened = sockets.length;
                assert.ok(opened >= 1, 'WebSocket da cozinha aberto');
                await sockets.at(-1).close({ code: 1006, reason: 'queda simulada' });
                await page.waitForSelector('#board-error:not(.hidden)', { timeout: 10_000 });
                assert.match(await page.textContent('#board-error'), /Tentando reconectar/);
                await waitFor(async () => sockets.length > opened, { timeoutMs: 20_000, label: 'nova conexão' });
                await page.waitForSelector('#board-error', { state: 'hidden', timeout: 20_000 });
            } catch (err) {
                await shot(page, 'cozinha-reconexao');
                throw err;
            }
        });

        it('cozinha: sessão JWT vencida volta para o login sem expor dados', async () => {
            const { page, context } = ctx.kitchenPage;
            try {
                page.on('dialog', (d) => d.accept());
                await page.evaluate(() => {
                    const key = 'pedacinho_kitchen_session';
                    const session = JSON.parse(localStorage.getItem(key));
                    session.expiresAt = Date.now() - 1000;
                    localStorage.setItem(key, JSON.stringify(session));
                });
                await page.reload();
                await page.waitForSelector('#login-form', { state: 'visible', timeout: 15_000 });
                assert.equal(await page.isVisible('#board'), false);
            } catch (err) {
                await shot(page, 'cozinha-jwt-vencido');
                throw err;
            } finally {
                await context.close();
            }
        });

        it('cliente: backend acordando (503 duas vezes) mostra aviso e carrega o cardápio sem recarregar a página', async () => {
            const context = await browser.newContext({ viewport: VIEWPORTS.celular, locale: 'pt-BR' });
            const page = await context.newPage();
            let menuCalls = 0;
            try {
                await page.route('**/api/v1/menu', (route) => {
                    menuCalls += 1;
                    return menuCalls <= 2
                        ? route.fulfill({ status: 503, contentType: 'application/json', body: '{"status":503}' })
                        : route.continue();
                });
                await page.goto(`${FRONT}/customer-app/index.html`);
                await page.waitForSelector('#menu-loading:has-text("iniciando")', { timeout: 10_000 });
                await page.locator('.meal-card').first().waitFor({ timeout: 30_000 });
                assert.equal(menuCalls, 3, 'duas falhas transitórias e uma tentativa bem-sucedida, sem repetição infinita');
                assert.equal(await page.isVisible('#menu-error'), false);
                assert.equal(await page.isVisible('#menu-loading'), false);
            } catch (err) {
                await shot(page, 'cliente-backend-acordando');
                throw err;
            } finally {
                await context.close();
            }
        });

        it('cliente: erro HTTP ao enviar o pedido mostra mensagem compreensível e reabilita o botão', async () => {
            const context = await browser.newContext({ viewport: VIEWPORTS.celular, timezoneId: noonTimezone(), locale: 'pt-BR' });
            const page = await context.newPage();
            try {
                await page.route('**/api/v1/orders', (route) => (route.request().method() === 'POST'
                    ? route.fulfill({ status: 503, contentType: 'application/json', body: JSON.stringify({ status: 503, message: 'Serviço indisponível' }) })
                    : route.continue()));
                await fillCustomerOrder(page, `Erro HTTP ${Date.now()}`);
                await page.click('#notes-submit');
                // Só mensagens VISÍVEIS: o aviso de falha do cardápio (#menu-error, role="alert") existe oculto na página.
                const visibleErrors = page.locator('#notes-error:not(:empty), #payment-error:not(:empty), [role="alert"]:not(:empty)')
                    .filter({ visible: true });
                await visibleErrors.first().waitFor({ timeout: 15_000 });
                const message = await visibleErrors.allTextContents();
                assert.ok(message.join(' ').trim().length > 10, 'mensagem para o cliente');
                assert.doesNotMatch(message.join(' '), /Exception|stack|undefined|null/i);
                await waitFor(async () => !(await page.isDisabled('#notes-submit')), { timeoutMs: 10_000, label: 'botão reabilitado' });
            } catch (err) {
                await shot(page, 'cliente-erro-http');
                throw err;
            } finally {
                await context.close();
            }
        });

        for (const [app, label] of Object.entries(APPS)) {
            for (const [device, viewport] of Object.entries(VIEWPORTS)) {
                it(`${label} (${device}): sem rolagem horizontal, sem violação de CSP e sem asset quebrado`, async () => {
                    const context = await browser.newContext({ viewport, locale: 'pt-BR' });
                    const page = await context.newPage();
                    const issues = watch(page);
                    try {
                        await page.goto(`${FRONT}/${app}/index.html`, { waitUntil: 'networkidle' });
                        const overflow = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
                        assert.ok(overflow <= 1, `rolagem horizontal de ${overflow}px`);
                        assert.deepEqual(issues.csp, []);
                        assert.deepEqual(issues.failedAssets, []);
                        assert.deepEqual(issues.errors, []);
                        const broken = await page.evaluate(() => [...document.images].filter((i) => i.complete && i.naturalWidth === 0).map((i) => i.src));
                        assert.deepEqual(broken, [], 'imagens quebradas');
                    } catch (err) {
                        await shot(page, `responsivo-${app}-${device}`);
                        throw err;
                    } finally {
                        await context.close();
                    }
                });
            }

            it(`${label}: acessibilidade (axe-core) sem violações críticas ou sérias`, async () => {
                const context = await browser.newContext({ viewport: VIEWPORTS.celular, locale: 'pt-BR' });
                const page = await context.newPage();
                try {
                    await page.goto(`${FRONT}/${app}/index.html`, { waitUntil: 'networkidle' });
                    // axe-core é injetado pelo Playwright (fora da CSP da página), só neste teste.
                    await page.evaluate(AXE_SOURCE);
                    const result = await page.evaluate(async () => window.axe.run(document, { resultTypes: ['violations'] }));
                    const severe = result.violations.filter((v) => ['critical', 'serious'].includes(v.impact))
                        .map((v) => `${v.impact} ${v.id}: ${v.nodes.slice(0, 3).map((n) => n.target.join(' ')).join(' | ')}`);
                    ctx.a11y = { ...(ctx.a11y ?? {}), [app]: result.violations.map((v) => `${v.impact} ${v.id} (${v.nodes.length})`) };
                    assert.deepEqual(severe, []);
                } finally {
                    await context.close();
                }
            });
        }

        // Bug de produção (17/12/2026): às vezes a Landing não aparecia até um F5. Duas causas, uma por teste.
        it('landing: aparece na primeira visita mesmo com o Google Fonts travado (nada bloqueia a pintura)', async () => {
            for (const [device, viewport] of [['celular', VIEWPORTS.celular], ['desktop', VIEWPORTS.desktop]]) {
                const context = await browser.newContext({ viewport, locale: 'pt-BR' });
                const page = await context.newPage();
                const issues = watch(page);
                // fonts.googleapis.com nunca responde: antes, o @import do CSS deixava a página em branco até ele responder
                await context.route(/fonts\.(googleapis|gstatic)\.com/, () => new Promise(() => {}));
                try {
                    await page.goto(`${FRONT}/landing-page/index.html`, { waitUntil: 'commit' });
                    // sem pintura, o requestAnimationFrame não roda e esta espera estoura o tempo
                    await page.waitForFunction(() => performance.getEntriesByName('first-contentful-paint').length > 0, null, { timeout: 3000 });
                    await page.waitForFunction(() => Number(getComputedStyle(document.querySelector('.hero__title')).opacity) === 1, null, { timeout: 3000 });
                    const links = await page.evaluate(() => Object.fromEntries([...document.querySelectorAll('[data-link]')]
                        .map((a) => [a.dataset.link, a.getAttribute('href')])));
                    assert.deepEqual(Object.keys(links).sort(), ['admin', 'customer', 'kitchen']);
                    assert.ok(Object.values(links).every((href) => /^http:\/\/localhost:\d+$/.test(href)), JSON.stringify(links));
                    assert.deepEqual(issues.csp, []);
                    assert.deepEqual(issues.errors, []);
                } catch (err) {
                    await shot(page, `landing-fontes-travadas-${device}`);
                    throw err;
                } finally {
                    await context.close();
                }
            }
        });

        it('landing: voltar de outro site pelo cache de voltar/avançar não deixa conteúdo invisível', async () => {
            for (const [device, viewport] of [['celular', VIEWPORTS.celular], ['desktop', VIEWPORTS.desktop]]) {
                const context = await browser.newContext({ viewport, locale: 'pt-BR' });
                const page = await context.newPage();
                try {
                    await page.goto(`${FRONT}/landing-page/index.html`, { waitUntil: 'load' });
                    await page.waitForFunction(() => document.documentElement.classList.contains('motion-ready'));
                    // O Chromium headless não usa o bfcache; os eventos são os mesmos que o navegador dispara ao guardar a
                    // página (pagehide persisted) e ao restaurá-la no botão Voltar (pageshow persisted).
                    await page.evaluate(() => {
                        dispatchEvent(new PageTransitionEvent('pagehide', { persisted: true }));
                        dispatchEvent(new PageTransitionEvent('pageshow', { persisted: true }));
                    });
                    // rola até cada elemento que ainda espera a entrada, como alguém lendo a página até o fim
                    await page.evaluate(async () => {
                        for (const el of [...document.querySelectorAll('[data-reveal]')]) {
                            el.scrollIntoView({ block: 'center' });
                            await new Promise((resolve) => setTimeout(resolve, 60));
                        }
                    });
                    await waitFor(async () => (await page.evaluate(() => [...document.querySelectorAll('[data-reveal]')]
                        .filter((el) => Number(getComputedStyle(el).opacity) < 1).length)) === 0,
                    { timeoutMs: 5000, label: `conteúdo visível depois de voltar (${device})` });
                } catch (err) {
                    await shot(page, `landing-bfcache-${device}`);
                    throw err;
                } finally {
                    await context.close();
                }
            }
        });

        // O mesmo @import de fontes bloqueava a primeira pintura do Customer App, da Kitchen e do Admin.
        it('Customer App, Kitchen e Admin aparecem com o Google Fonts travado (nada bloqueia a pintura)', async () => {
            const heading = { 'customer-app': '.app-header__title', 'kitchen-dashboard': '.auth-card__title', admin: '#login-gate .auth-card__title' };
            for (const [app, selector] of Object.entries(heading)) {
                for (const [device, viewport] of [['celular', VIEWPORTS.celular], ['desktop', VIEWPORTS.desktop]]) {
                    const context = await browser.newContext({ viewport, locale: 'pt-BR' });
                    const page = await context.newPage();
                    const issues = watch(page);
                    await context.route(/fonts\.(googleapis|gstatic)\.com/, () => new Promise(() => {}));
                    try {
                        await page.goto(`${FRONT}/${app}/index.html`, { waitUntil: 'commit' });
                        // sem pintura, o requestAnimationFrame não roda e esta espera estoura o tempo
                        await page.waitForFunction((sel) => performance.getEntriesByName('first-contentful-paint').length > 0
                            && document.querySelector(sel)?.getClientRects().length > 0, selector, { timeout: 3000 });
                        assert.deepEqual(issues.csp, []);
                        assert.deepEqual(issues.errors, []);
                        assert.deepEqual(issues.failedAssets, []);
                    } catch (err) {
                        await shot(page, `fontes-travadas-${app}-${device}`);
                        throw err;
                    } finally {
                        await context.close();
                    }
                }
            }
        });

        it('cozinha: voltar pelo cache de voltar/avançar mantém os contadores das colunas', async () => {
            const context = await browser.newContext({ viewport: VIEWPORTS.desktop, locale: 'pt-BR' });
            const page = await context.newPage();
            try {
                await page.goto(`${FRONT}/kitchen-dashboard/index.html`, { waitUntil: 'load' });
                await page.waitForFunction(() => document.querySelectorAll('.column__count').length === 4);
                // eventos que o navegador dispara ao guardar a página (pagehide persisted) e restaurá-la (pageshow persisted)
                await page.evaluate(() => {
                    dispatchEvent(new PageTransitionEvent('pagehide', { persisted: true }));
                    dispatchEvent(new PageTransitionEvent('pageshow', { persisted: true }));
                });
                assert.equal(await page.locator('.column__count').count(), 4, 'contadores continuam depois de voltar');
            } finally {
                await context.close();
            }
        });

        it('imagens do cardápio carregam no Customer App (catálogo real do E2E)', async () => {
            const context = await browser.newContext({ viewport: VIEWPORTS.celular });
            const page = await context.newPage();
            await page.goto(`${FRONT}/customer-app/index.html`, { waitUntil: 'networkidle' });
            const meal = page.locator('.meal-card img').first();
            await meal.waitFor();
            assert.ok(await meal.evaluate((i) => i.complete && i.naturalWidth > 0), CATALOG.meal.image);
            await context.close();
        });
    });
}
