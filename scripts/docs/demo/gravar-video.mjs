/**
 * Grava o vídeo de demonstração do README com o sistema REAL rodando localmente (ver ambiente.mjs).
 *
 *   mvn -DskipTests package && node scripts/docs/demo/gravar-video.mjs
 *
 * O Customer App e a Kitchen Dashboard rodam lado a lado em iframes de um "palco" 1920x1080 (palco.html), que só
 * acrescenta moldura, legendas e um cursor visível. Os quadros vêm do screencast do Chromium (CDP) e o ffmpeg monta o
 * MP4. A OpenPix e a Meta são SIMULADAS; nenhum pagamento ou mensagem real acontece. Dados fictícios.
 *
 * Saída: docs/assets/readme/video/pedacinhos-de-maria-sem-legendas.mp4 (versão sem legendas de narração).
 * A versão com legendas sincronizadas é gerada depois, a partir deste arquivo, por legendar-video.py.
 */
import { mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { startDemo, chromium, FRONT, SECRETS, noonTimezone, CUSTOMER } from './ambiente.mjs';

const OUT = fileURLToPath(new URL('../../../docs/assets/readme/video/', import.meta.url));
const FRAMES = process.env.DEMO_FRAMES_DIR ?? '/tmp/pedacinhos-demo-frames';
const STAGE = readFileSync(new URL('./palco.html', import.meta.url), 'utf8');
mkdirSync(OUT, { recursive: true });
rmSync(FRAMES, { recursive: true, force: true });
mkdirSync(FRAMES, { recursive: true });

const demo = await startDemo();
const browser = await chromium.launch();
const context = await browser.newContext({ viewport: { width: 1920, height: 1080 }, timezoneId: noonTimezone(), locale: 'pt-BR' });
await context.grantPermissions(['clipboard-read', 'clipboard-write'], { origin: FRONT });
const page = await context.newPage();
page.on('dialog', (d) => d.accept());
await page.route(`${FRONT}/__palco__.html`, (route) => route.fulfill({ contentType: 'text/html; charset=utf-8', body: STAGE }));

const wait = (ms) => page.waitForTimeout(ms);
const stage = (fn, ...args) => page.evaluate(([name, a]) => window.stage[name](...a), [fn, args]);
const caption = (title, text) => stage('caption', title, text);
const customer = page.frameLocator('#customer');
const kitchen = page.frameLocator('#kitchen');

async function pointAt(locator) {
    await locator.evaluate((el) => el.scrollIntoView({ behavior: 'smooth', block: 'center' }));
    await wait(650);
    const box = await locator.boundingBox();
    const x = box.x + box.width / 2;
    const y = box.y + box.height / 2;
    await stage('cursor', x, y);
    await wait(800);
    return { x, y };
}
async function click(locator, { pause = 500 } = {}) {
    const { x, y } = await pointAt(locator);
    await stage('ripple', x, y);
    await locator.click();
    await wait(pause);
}
async function type(locator, text) {
    await click(locator, { pause: 150 });
    await locator.pressSequentially(text, { delay: 85 });
    await wait(350);
}
async function ring(locator, ms = 2200) {
    await locator.evaluate((el) => el.scrollIntoView({ behavior: 'smooth', block: 'center' }));
    await wait(500);
    await stage('ring', await locator.boundingBox());
    await wait(ms);
    await stage('ring', null);
}

/** Monta o pedido no celular. fast=true encurta as pausas (segundo pedido). */
async function buildOrder({ fast = false } = {}) {
    const p = fast ? 150 : 700;
    await click(customer.locator('.meal-card', { hasText: 'Feijoada completa' }), { pause: p });
    await click(customer.locator('.side-dish-card', { hasText: 'Batata frita' }), { pause: p });
    await click(customer.locator('#side-dish-continue'));
    await click(customer.locator('.extra-item', { hasText: 'Ovo frito' }), { pause: p });
    await click(customer.locator('#extras-continue'));
    await click(customer.locator('.drink-card', { hasText: 'Guaraná lata' }), { pause: p });
    if (!fast) await ring(customer.locator('#drinks-estimated-total').locator('xpath=..'), 2600);
    await click(customer.locator('#drinks-continue'));
    if (!fast) await caption('3. Dados mínimos, sem cadastro', 'Nome, horário de retirada (11:00 às 15:30), telefone só para viagem e o consentimento para o aviso por WhatsApp.');
    await type(customer.locator('#input-customer-name'), fast ? 'Lucas' : CUSTOMER.name);
    await click(customer.locator('#name-continue'));
    await click(customer.locator('#input-pickup-time'), { pause: 300 });
    await customer.locator('#input-pickup-time').fill(fast ? '13:45' : CUSTOMER.pickup);
    await wait(500);
    await click(customer.locator('#pickup-time-continue'));
    await click(customer.locator('label:has(input[name="order-type"][value="TAKEAWAY"])'), { pause: p });
    await click(customer.locator('#order-type-continue'));
    await type(customer.locator('#input-phone-number'), fast ? '21900000009' : CUSTOMER.phone);
    await click(customer.locator('label[for="input-whatsapp-consent"]'), { pause: p });
    await click(customer.locator('#phone-continue'));
    await click(customer.locator('label:has(input[name="disposable-cutlery"][value="no"])'), { pause: p });
    await click(customer.locator('#cutlery-continue'));
    await customer.locator('#step-payment:not(.hidden)').waitFor();
}

const frames = [];
let cdp;
let stopWall = 0;
try {
    // Preparação, escondida atrás do cartão de abertura.
    await page.goto(`${FRONT}/__palco__.html`);
    await stage('card', `<img class="logo" src="/customer-app/favicon.svg" alt=""><h1>Pedacinhos de Maria</h1>
        <p class="sub">Sistema de pedidos de um restaurante familiar: do cardápio no celular à cozinha em tempo real.</p>
        <p class="small">Gravado no ambiente local de testes: backend real (Java 21 + Spring Boot), MongoDB e WebSocket/STOMP reais.<br>
        OpenPix e WhatsApp simulados. Dados fictícios.</p>`);
    await stage('layout', 'split');
    await page.locator('#landing').evaluate((f, url) => { f.src = url; }, `${FRONT}/landing-page/index.html`);
    await page.locator('#customer').evaluate((f, url) => { f.src = url; }, `${FRONT}/customer-app/index.html`);
    await page.locator('#kitchen').evaluate((f, url) => { f.src = url; }, `${FRONT}/kitchen-dashboard/index.html`);
    await kitchen.locator('#login-email:not([disabled])').waitFor();
    await kitchen.locator('#login-email').fill(SECRETS.ownerEmail);
    await kitchen.locator('#login-password').fill(SECRETS.ownerPassword);
    await kitchen.locator('#login-submit').click();
    await kitchen.locator('#start-shift-button').click();
    await kitchen.locator('#board').waitFor({ state: 'visible' });
    await customer.locator('.meal-card').first().waitFor();
    await stage('layout', 'landing');

    cdp = await context.newCDPSession(page);
    let n = 0;
    cdp.on('Page.screencastFrame', async ({ data, metadata, sessionId }) => {
        n += 1;
        const file = `${FRAMES}/f${String(n).padStart(6, '0')}.jpg`;
        writeFileSync(file, Buffer.from(data, 'base64'));
        frames.push({ file, t: metadata.timestamp, wall: Date.now() / 1000 });
        await cdp.send('Page.screencastFrameAck', { sessionId }).catch(() => {});
    });
    await cdp.send('Page.startScreencast', { format: 'jpeg', quality: 92, maxWidth: 1920, maxHeight: 1080, everyNthFrame: 1 });

    // Cena 1: abertura e landing
    await wait(5500);
    await stage('hideCard');
    await caption('Landing Page', 'A porta de entrada pública: leva ao cardápio do cliente, à cozinha e ao painel administrativo.');
    await wait(2500);
    const landing = page.frameLocator('#landing');
    await landing.locator('body').evaluate(() => window.scrollTo({ top: 700, behavior: 'smooth' }));
    await wait(2500);
    await landing.locator('body').evaluate(() => window.scrollTo({ top: 0, behavior: 'smooth' }));
    await wait(1500);

    // Cena 2: cardápio
    await stage('layout', 'split');
    await caption('1. O cliente abre o cardápio', 'Sem login nem cadastro. Pratos, acompanhamentos e bebidas vêm da API, só os itens ativos.');
    await wait(2500);
    await customer.locator('body').evaluate(() => window.scrollTo({ top: 520, behavior: 'smooth' }));
    await wait(1500);
    await customer.locator('body').evaluate(() => window.scrollTo({ top: 0, behavior: 'smooth' }));
    await wait(900);

    // Cena 3: montagem do pedido
    await caption('2. Monta o pedido', 'Prato, acompanhamento, extra e bebida. O total na tela é uma estimativa: o backend recalcula e grava o valor oficial.');
    await buildOrder();

    // Cena 4: pagamento no balcão
    await caption('4. Pagamento no balcão', 'Dinheiro, PIX presencial, crédito ou débito. A cobrança acontece no restaurante: nenhuma cobrança online é criada.');
    await click(customer.locator('#payment-mode-counter'), { pause: 900 });
    await ring(customer.locator('#payment-counter-view'), 2600);
    await click(customer.locator('label:has(input[name="payment-method"][value="CASH"])'));
    await click(customer.locator('#payment-continue'));
    await click(customer.locator('#notes-submit'), { pause: 300 });

    // Cena 5 e 6: confirmação, persistência e cozinha em tempo real
    await caption('5. Pedido confirmado e entregue à cozinha na hora', 'O backend grava o pedido como RECEIVED e o publica no tópico STOMP /topic/kitchen-orders.');
    await customer.locator('#step-confirmation:not(.hidden)').waitFor();
    const order = await demo.db.collection('orders').findOne({ customerName: CUSTOMER.name });
    const ticket = kitchen.locator(`[data-order-code="${order.order_code}"]`);
    await ticket.waitFor();
    await wait(600);
    await stage('hideCursor');
    await ring(ticket, 3200);
    const payments = await demo.db.collection('payments').countDocuments({ order_code: order.order_code });
    await caption('Por dentro do backend', 'O que o Spring Boot fez com esse pedido, e o documento real gravado no MongoDB.');
    await stage('panel', `<h3>Spring Boot + MongoDB</h3><div class="flow">
        <div class="step"><b>POST</b><span><code>/api/v1/orders</code> com chave de idempotência: um toque duplo não cria dois pedidos.</span></div>
        <div class="step"><b>Valida</b><span>Horário de retirada, itens ativos do cardápio e telefone (pedido para viagem).</span></div>
        <div class="step"><b>Calcula</b><span>Preços do cardápio copiados para o pedido e total recalculado no servidor.</span></div>
        <div class="step"><b>Grava</b><span>Coleção <code>orders</code>, status <code>RECEIVED</code>. Pagamento no balcão: ${payments} documento(s) em <code>payments</code>.</span></div>
        <div class="step"><b>Publica</b><span><code>/topic/kitchen-orders</code> (só sessões autenticadas da cozinha) e <code>/topic/order-status/${order.order_code}</code> (cliente).</span></div>
        </div><pre class="doc">${JSON.stringify({
            order_code: order.order_code, status: order.status, paymentMode: order.paymentMode, paymentMethod: order.paymentMethod,
            total: String(order.totalPrice), orderType: order.orderType, confirmedAt: order.confirmedAt ?? null,
        }, null, 2)}</pre>`);
    await stage('revealSteps');
    await wait(9000);
    await stage('panel', null);

    // Cena 7: preparo
    await caption('6. A cozinha inicia o preparo', 'O ticket muda de coluna e o cliente vê o novo status no celular, pelo WebSocket.');
    await click(ticket.locator('.ticket__action'), { pause: 1200 });
    await ring(customer.locator('#status-badge'), 2400);

    // Cena 8: pronto
    await caption('7. Pedido pronto (READY)', 'A cozinha marca o pedido como pronto; o status do cliente é atualizado em tempo real.');
    await click(kitchen.locator(`[data-order-code="${order.order_code}"] .ticket__action`), { pause: 1200 });
    await ring(customer.locator('#status-badge'), 2200);
    await caption('Aviso por WhatsApp', 'Botão manual, só para quem consentiu. Aqui a API da Meta é um simulador: a entrega real ainda depende de homologação.');
    await click(kitchen.locator(`[data-order-code="${order.order_code}"] [data-role="notify-button"]`), { pause: 1500 });
    await ring(kitchen.locator(`[data-order-code="${order.order_code}"]`), 2600);

    // Cena 9: pagamento online
    await stage('hideCursor');
    await stage('card', `<h1 style="font-size:64px">Pagamento ONLINE</h1>
        <p class="sub">Somente PIX Copia e Cola, exibido no próprio app. Sem cartão, sem redirecionamento.</p>
        <p class="small">O pedido só chega à cozinha depois de uma confirmação de pagamento validada.<br>
        Nesta demonstração a OpenPix é simulada: nenhum pagamento real é feito.</p>`);
    await customer.locator('body').evaluate(() => window.location.reload());
    await customer.locator('.meal-card').first().waitFor();
    await wait(5000);
    await stage('hideCard');
    await caption('8. Pedido ONLINE: PIX Copia e Cola', 'O cliente escolhe pagar agora com PIX. O pedido nasce PENDING_PAYMENT.');
    await buildOrder({ fast: true });
    await click(customer.locator('#payment-mode-online'), { pause: 600 });
    if (await customer.locator('#payment-continue').isVisible()) await click(customer.locator('#payment-continue'));
    await click(customer.locator('#notes-submit'), { pause: 300 });
    await customer.locator('.pix__code').waitFor();
    await wait(800);
    await ring(customer.locator('.pix__code'), 2400);
    await click(customer.locator('button', { hasText: 'Copiar código PIX' }), { pause: 1200 });
    const online = await demo.db.collection('orders').findOne({ customerName: 'Lucas' });
    await caption('A cozinha ainda não recebeu este pedido', 'Enquanto o pagamento não é confirmado, o pedido não aparece no quadro e não pode ser preparado.');
    await stage('hideCursor');
    await ring(page.locator('#kitchen-frame'), 3000);

    // Cena 9b: confirmação simulada pelo caminho real (webhook assinado → SQS → consumer → backend)
    await caption('Confirmação do pagamento (simulada)', 'O evento percorre o caminho real da arquitetura: webhook assinado, fila e verificação no backend.');
    await stage('panel', `<h3>Do PIX pago até a cozinha</h3><div class="flow">
        <div class="step"><b>OpenPix</b><span>Envia o webhook <code>OPENPIX:CHARGE_COMPLETED</code> (aqui, um simulador local).</span></div>
        <div class="step"><b>Lambda</b><span>Webhook valida a assinatura RSA-SHA256 do corpo e enfileira o evento no SQS.</span></div>
        <div class="step"><b>SQS</b><span>Fila com retentativas; depois de 5 falhas, o evento vai para a DLQ.</span></div>
        <div class="step"><b>Lambda</b><span>Consumer assina com HMAC-SHA256 e chama <code>/internal/payments/{id}/events</code>.</span></div>
        <div class="step"><b>Backend</b><span>Consulta a cobrança na OpenPix, confere valor e referência, marca <code>PAID</code> e libera o pedido uma única vez.</span></div>
        </div>`);
    await stage('revealSteps');
    await wait(3500);
    const status = await demo.payOnline(online.order_code);
    if (status !== 200) throw new Error(`webhook simulado recusado: ${status}`);
    const paidTicket = kitchen.locator(`[data-order-code="${online.order_code}"]`);
    await paidTicket.waitFor({ timeout: 20_000 });
    await wait(2500);
    await stage('panel', null);
    await caption('Pagamento confirmado: o pedido chega à cozinha', 'O ticket mostra "Pago online · PIX". O celular do cliente sai da tela do PIX.');
    await ring(paidTicket, 3200);
    await ring(customer.locator('#step-confirmation'), 2400);

    // Cena 10: encerramento
    await stage('hideCursor');
    await stage('card', `<h1 style="font-size:60px">Pedacinhos de Maria</h1>
        <div class="grid">
          <div>Java 21 · Spring Boot 3.5<small>monólito modular, Spring Security + JWT</small></div>
          <div>MongoDB<small>pedidos, pagamentos, índices TTL</small></div>
          <div>WebSocket / STOMP<small>cozinha e cliente em tempo real</small></div>
          <div>PIX Copia e Cola · OpenPix<small>webhook → AWS Lambda → SQS/DLQ → backend</small></div>
          <div>HTML, CSS e JavaScript<small>4 frontends estáticos, sem framework</small></div>
          <div>GitHub Actions<small>backend, MongoDB, frontends, Lambdas, E2E local</small></div>
        </div>
        <p class="small">Fluxos testados no CI com provedores simulados. PIX real e WhatsApp real: pendentes de homologação externa.</p>`);
    await wait(8000);
} finally {
    stopWall = Date.now() / 1000;
    if (cdp) await cdp.send('Page.stopScreencast').catch(() => {});
    await browser.close();
    await demo.stopAll();
}

// Montagem: cada quadro dura até o próximo (o screencast só envia quadros quando a tela muda).
const lines = [];
for (let i = 0; i < frames.length; i += 1) {
    // O último quadro dura até o fim da gravação (tela parada não gera quadros novos).
    const next = frames[i + 1]?.t ?? frames[i].t + Math.max(0.5, stopWall - frames[i].wall);
    lines.push(`file '${frames[i].file}'`, `duration ${Math.max(0.001, next - frames[i].t).toFixed(4)}`);
}
lines.push(`file '${frames.at(-1).file}'`);
writeFileSync(`${FRAMES}/lista.txt`, lines.join('\n'));
const mp4 = `${OUT}pedacinhos-de-maria-sem-legendas.mp4`;
execFileSync('ffmpeg', ['-y', '-loglevel', 'error', '-f', 'concat', '-safe', '0', '-i', `${FRAMES}/lista.txt`,
    '-vf', 'fps=30,format=yuv420p', '-c:v', 'libx264', '-preset', 'slow', '-crf', '24', '-movflags', '+faststart', mp4]);
console.log(`vídeo: ${mp4} (${frames.length} quadros capturados)`);
