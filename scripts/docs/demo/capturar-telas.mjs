/**
 * Gera as capturas de tela do README a partir do sistema REAL rodando localmente (ver ambiente.mjs).
 *
 *   mvn -DskipTests package && node scripts/docs/demo/capturar-telas.mjs
 *
 * Saída: docs/assets/readme/telas/*.png. Dados fictícios; OpenPix e Meta simuladas.
 */
import { mkdirSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { startDemo, chromium, FRONT, SECRETS, api, login, noonTimezone, CUSTOMER } from './ambiente.mjs';

const OUT = fileURLToPath(new URL('../../../docs/assets/readme/telas/', import.meta.url));
mkdirSync(OUT, { recursive: true });

const PHONE = { viewport: { width: 390, height: 844 }, deviceScaleFactor: 2, isMobile: true, hasTouch: true };
const DESKTOP = { viewport: { width: 1440, height: 900 }, deviceScaleFactor: 1 };

const shot = (page, name, opts = {}) => page.screenshot({ path: `${OUT}${name}.png`, ...opts });
const settle = (page) => page.waitForTimeout(600); // fim das animações de entrada

/** Percorre o assistente do Customer App até a etapa de pagamento, fotografando as etapas pedidas. */
async function buildOrder(page, { capture }) {
    await page.goto(`${FRONT}/customer-app/index.html`);
    await page.waitForSelector('.meal-card');
    await settle(page);
    if (capture) await shot(page, '02-cliente-cardapio');
    await page.locator('.meal-card', { hasText: 'Feijoada completa' }).click();
    await page.waitForSelector('#step-side-dish:not(.hidden)');
    await page.locator('.side-dish-card', { hasText: 'Batata frita' }).click();
    await settle(page);
    if (capture) await shot(page, '03-cliente-acompanhamento');
    await page.click('#side-dish-continue');
    await page.locator('.extra-item', { hasText: 'Ovo frito' }).click();
    await page.click('#extras-continue');
    await page.locator('.drink-card', { hasText: 'Guaraná lata' }).click();
    await page.waitForFunction(() => /48,40/.test(document.querySelector('#drinks-estimated-total')?.textContent ?? ''));
    await settle(page);
    if (capture) await shot(page, '04-cliente-bebidas-e-total');
    await page.click('#drinks-continue');
    await page.fill('#input-customer-name', CUSTOMER.name);
    await page.click('#name-continue');
    await page.fill('#input-pickup-time', CUSTOMER.pickup);
    await page.click('#pickup-time-continue');
    await page.locator('label:has(input[name="order-type"][value="TAKEAWAY"])').click();
    await page.click('#order-type-continue');
    await page.fill('#input-phone-number', CUSTOMER.phone);
    await page.locator('label[for="input-whatsapp-consent"]').click();
    await page.click('#phone-continue');
    await page.locator('label:has(input[name="disposable-cutlery"][value="no"])').click();
    await page.click('#cutlery-continue');
    await page.waitForSelector('#step-payment:not(.hidden)');
}

/** Pedidos extras pela API, com itens variados, para o quadro da cozinha não ficar vazio. */
async function backgroundOrders() {
    const menu = (await api('/api/v1/menu')).json;
    const sides = (await api('/api/v1/side-dishes')).json;
    const meal = (name) => menu.meals.find((m) => m.name === name).id;
    const side = (name) => sides.find((s) => s.name === name).id;
    const drink = (name) => menu.drinks.find((d) => d.name === name).id;
    const orders = [
        ['João', 'Bife a cavalo', 'Purê de batata', ['Coca-Cola lata'], 'CASH', 'DINE_IN'],
        ['Rita', 'Frango grelhado', 'Salada de legumes', ['Água com gás'], 'CREDIT_CARD', 'TAKEAWAY'],
        ['Paulo', 'Costela com batata', 'Couve refogada', [], 'PIX', 'DINE_IN'],
    ];
    const codes = [];
    let n = 0;
    for (const [customerName, m, s, drinks, paymentMethod, orderType] of orders) {
        n += 1;
        const res = await api('/api/v1/orders', {
            method: 'POST',
            headers: { 'Idempotency-Key': crypto.randomUUID() },
            body: {
                customerName, mealId: meal(m), sideDishId: side(s), drinkIds: drinks.map(drink), pickupTime: '13:00',
                orderType, needsDisposableCutlery: false, paymentMode: 'AT_COUNTER', paymentMethod,
                ...(orderType === 'TAKEAWAY' ? { phoneNumber: `2190000000${n + 1}`, whatsappOptIn: true, whatsappConsentTextVersion: 'v1' } : {}),
            },
        });
        if (res.status !== 201) throw new Error(`pedido de fundo recusado: ${res.status} ${JSON.stringify(res.json)}`);
        codes.push(res.json.orderCode);
    }
    return codes;
}

async function kitchenAdvance(token, code, status) {
    const res = await api(`/api/v1/kitchen/orders/${code}/status`, { method: 'PATCH', token, body: { newStatus: status } });
    if (res.status !== 200) throw new Error(`PATCH ${code} → ${status}: ${res.status}`);
}

const demo = await startDemo();
const browser = await chromium.launch();
try {
    const tz = noonTimezone();

    // Landing
    const landing = await (await browser.newContext({ ...DESKTOP })).newPage();
    await landing.goto(`${FRONT}/landing-page/index.html`);
    await settle(landing);
    await shot(landing, '01-landing');

    // Cozinha aberta antes dos pedidos: o ticket chega pelo WebSocket.
    const kitchenCtx = await browser.newContext({ ...DESKTOP });
    const kitchen = await kitchenCtx.newPage();
    kitchen.on('dialog', (d) => d.accept());
    await kitchen.goto(`${FRONT}/kitchen-dashboard/index.html`);
    await kitchen.waitForSelector('#login-email:not([disabled])');
    await settle(kitchen);
    await shot(kitchen, '09-cozinha-login');
    await kitchen.fill('#login-email', SECRETS.ownerEmail);
    await kitchen.fill('#login-password', SECRETS.ownerPassword);
    await kitchen.click('#login-submit');
    await kitchen.waitForSelector('#start-shift-button', { state: 'visible' });
    await kitchen.click('#start-shift-button');
    await kitchen.waitForSelector('#board', { state: 'visible' });

    const token = await login();
    const [joao, rita, paulo] = await backgroundOrders();
    await kitchenAdvance(token, rita, 'PREPARING');
    await kitchenAdvance(token, paulo, 'PREPARING');
    await kitchenAdvance(token, paulo, 'READY');

    // Cliente: pedido no balcão, cartão de débito.
    const customerCtx = await browser.newContext({ ...PHONE, timezoneId: tz, locale: 'pt-BR' });
    const customer = await customerCtx.newPage();
    await buildOrder(customer, { capture: true });
    await customer.click('#payment-mode-counter');
    await customer.waitForSelector('#payment-counter-view:not(.hidden)');
    await customer.locator('label:has(input[name="payment-method"][value="DEBIT_CARD"])').click();
    await settle(customer);
    await shot(customer, '05-cliente-pagamento-balcao');
    await customer.click('#payment-continue');
    await customer.waitForSelector('#notes-submit', { state: 'visible' });
    await customer.click('#notes-submit');
    await customer.waitForSelector('#step-confirmation:not(.hidden)');
    await settle(customer);
    await shot(customer, '06-cliente-pedido-confirmado');
    const marina = (await demo.db.collection('orders').findOne({ customerName: CUSTOMER.name })).order_code;

    const ticket = kitchen.locator(`[data-order-code="${marina}"]`);
    await ticket.waitFor();
    await kitchen.waitForTimeout(800);
    await shot(kitchen, '10-cozinha-novo-pedido');
    await ticket.locator('.ticket__action').click();
    await kitchen.waitForTimeout(800);
    await kitchen.evaluate(() => window.scrollTo(0, 0));
    await shot(kitchen, '11-cozinha-em-preparo');
    await kitchen.locator(`[data-order-code="${marina}"] .ticket__action`).click();
    await kitchen.waitForTimeout(800);
    await kitchen.evaluate(() => window.scrollTo(0, 0));
    await shot(kitchen, '12-cozinha-pronto');
    await customer.waitForFunction(() => /pronto/i.test(document.querySelector('#status-badge')?.textContent ?? ''));
    await customer.locator('#status-badge').evaluate((el) => el.scrollIntoView({ block: 'center' }));
    await settle(customer);
    await shot(customer, '07-cliente-status-pronto');
    void joao;

    // Cliente: pedido ONLINE (PIX Copia e Cola) com a OpenPix SIMULADA.
    const pixCtx = await browser.newContext({ ...PHONE, timezoneId: tz, locale: 'pt-BR' });
    const pix = await pixCtx.newPage();
    await buildOrder(pix, { capture: false });
    await pix.click('#payment-mode-online');
    if (await pix.isVisible('#payment-continue')) await pix.click('#payment-continue');
    await pix.waitForSelector('#notes-submit', { state: 'visible' });
    await pix.click('#notes-submit');
    await pix.waitForSelector('.pix__code');
    await settle(pix);
    await shot(pix, '08-cliente-pix-copia-e-cola');

    // Admin (a conta da proprietária do ambiente de testes ganha um nome de exibição neutro)
    await demo.db.collection('users').updateOne({ email: SECRETS.ownerEmail }, { $set: { name: 'Proprietária' } });
    const admin = await (await browser.newContext({ ...DESKTOP })).newPage();
    await admin.goto(`${FRONT}/admin/index.html`);
    await admin.waitForSelector('#login-email:not([disabled])');
    await admin.fill('#login-email', SECRETS.ownerEmail);
    await admin.fill('#login-password', SECRETS.ownerPassword);
    await admin.click('#login-submit');
    await admin.waitForSelector('#panel', { state: 'visible' });
    await admin.waitForSelector('.user-card');
    await settle(admin);
    await shot(admin, '13-admin-contas');

    console.log('capturas geradas em', OUT);
} finally {
    await browser.close();
    await demo.stopAll();
}
