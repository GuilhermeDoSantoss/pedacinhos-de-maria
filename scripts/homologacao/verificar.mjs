#!/usr/bin/env node
/**
 * Verificação de um ambiente REAL (homologação ou produção) depois que as credenciais estiverem configuradas.
 *
 * Por padrão é SOMENTE LEITURA: health, MongoDB (pelo health), cardápio, disponibilidade do PIX, rotas protegidas,
 * cabeçalhos, CORS, frontends, WebSocket, webhook da OpenPix na AWS, filas SQS/DLQ (AWS CLI, só leitura) e o
 * desafio de verificação do webhook da Meta. Nada é criado.
 *
 * Escritas só com flags explícitas e só onde fazem sentido:
 *   --pedido-balcao      cria UM pedido de balcão "TESTE HOMOLOGACAO" (homologação; em produção exige
 *                        --permitir-escrita-em-producao e CONFIRMO_PRODUCAO="SIM, ESCREVER EM PRODUCAO")
 *   --fluxo-cozinha      com KITCHEN_EMAIL/KITCHEN_PASSWORD: leva esse pedido a PREPARING e READY
 *   --cobranca-pix       cria pedido online + cobrança PIX. SOMENTE em ambiente não produtivo e com
 *                        CONFIRMO_COBRANCA_SANDBOX=SIM. Em produção é sempre recusado por este script: o primeiro
 *                        pagamento real é feito pela tela, por uma pessoa (docs/operations/FINALIZACAO-PROJETO.md).
 *
 * Uso:
 *   node scripts/homologacao/verificar.mjs --ambiente hml [--pedido-balcao] [--fluxo-cozinha] [--cobranca-pix]
 *     [--relatorio saida.json]
 * Variáveis opcionais (nunca impressas): KITCHEN_EMAIL, KITCHEN_PASSWORD, WEBHOOK_URL (URL de saída do SAM),
 *   SQS_QUEUE_URL, SQS_DLQ_URL (exigem AWS CLI autenticada), WHATSAPP_VERIFY_TOKEN, TELEFONE_EQUIPE (aviso READY).
 * Código de saída: 0 sem falhas, 1 com falha, 2 uso inválido ou escrita recusada.
 */
import { readFileSync, writeFileSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { randomUUID } from 'node:crypto';

const args = process.argv.slice(2);
const flag = (name) => args.includes(name);
const option = (name) => { const i = args.indexOf(name); return i >= 0 ? args[i + 1] : undefined; };

const ambientes = JSON.parse(readFileSync(new URL('./ambientes.json', import.meta.url), 'utf8'));
const nome = option('--ambiente');
const amb = ambientes[nome];
if (!amb) {
    console.error(`uso: --ambiente ${Object.keys(ambientes).join('|')}`);
    process.exit(2);
}
const API = amb.api.replace(/\/$/, '');
const results = [];
const sensitive = [process.env.KITCHEN_PASSWORD, process.env.WHATSAPP_VERIFY_TOKEN].filter(Boolean);
const redact = (text) => sensitive.reduce((t, s) => t.split(s).join('***'), String(text));

async function step(name, fn, { skipIf } = {}) {
    if (skipIf) {
        results.push({ status: 'PULADO', name, detail: skipIf });
        return undefined;
    }
    try {
        const detail = await fn();
        results.push({ status: 'OK', name, detail: detail ?? '' });
        return detail;
    } catch (err) {
        results.push({ status: 'FALHA', name, detail: redact(err.message) });
        return undefined;
    }
}

function expect(condition, message) {
    if (!condition) throw new Error(message);
}

async function http(path, { method = 'GET', body, token, headers = {}, base = API, timeoutMs = 90_000 } = {}) {
    const res = await fetch(path.startsWith('http') ? path : `${base}${path}`, {
        method,
        headers: { ...(body ? { 'content-type': 'application/json' } : {}), ...(token ? { authorization: `Bearer ${token}` } : {}), ...headers },
        body: body ? JSON.stringify(body) : undefined,
        redirect: 'manual',
        signal: AbortSignal.timeout(timeoutMs), // o Render gratuito pode estar dormindo: o primeiro acesso demora
    });
    const text = await res.text();
    let json;
    try { json = JSON.parse(text); } catch { /* não é JSON */ }
    return { status: res.status, headers: res.headers, text, json };
}

function stomp(url, headers = {}, subscribe) {
    return new Promise((resolve) => {
        const ws = new WebSocket(url);
        const frames = [];
        const done = (result) => { try { ws.close(); } catch { /* */ } resolve(result); };
        const timer = setTimeout(() => done({ frames, timeout: true }), 15_000);
        const send = (cmd, h) => ws.send(`${[cmd, ...Object.entries(h).map(([k, v]) => `${k}:${v}`), '', ''].join('\n')}\0`);
        ws.onopen = () => send('CONNECT', { 'accept-version': '1.2', 'heart-beat': '0,0', ...headers });
        ws.onmessage = (e) => {
            const command = String(e.data).split('\n')[0];
            frames.push(command);
            if (command === 'CONNECTED' && subscribe) {
                send('SUBSCRIBE', { id: 'sub-0', destination: subscribe });
                setTimeout(() => { clearTimeout(timer); done({ frames }); }, 1500);
            } else if (command === 'CONNECTED' || command === 'ERROR') {
                clearTimeout(timer);
                done({ frames });
            }
        };
        ws.onclose = () => { clearTimeout(timer); done({ frames, closed: true }); };
        ws.onerror = () => {};
    });
}

const wsUrl = `${API.replace(/^http/, 'ws')}/ws`;
const escritaEmProducao = amb.producao && flag('--permitir-escrita-em-producao')
    && process.env.CONFIRMO_PRODUCAO === 'SIM, ESCREVER EM PRODUCAO';
const querEscrever = flag('--pedido-balcao') || flag('--fluxo-cozinha') || flag('--cobranca-pix');
if (amb.producao && querEscrever && !escritaEmProducao) {
    console.error('Escrita em PRODUÇÃO recusada: exige --permitir-escrita-em-producao e CONFIRMO_PRODUCAO="SIM, ESCREVER EM PRODUCAO".');
    process.exit(2);
}
if (flag('--cobranca-pix') && (amb.producao || process.env.CONFIRMO_COBRANCA_SANDBOX !== 'SIM')) {
    console.error('Cobrança PIX recusada: só em ambiente não produtivo (OpenPix sandbox) e com CONFIRMO_COBRANCA_SANDBOX=SIM.');
    process.exit(2);
}

console.log(`Ambiente: ${nome} — ${amb.descricao}${amb.producao ? ' (PRODUÇÃO)' : ''}`);

// ---------- somente leitura ----------
await step('API: /actuator/health UP (inclui a conexão com o MongoDB)', async () => {
    const res = await http('/actuator/health');
    expect(res.status === 200 && res.json?.status === 'UP', `status ${res.status} ${res.text.slice(0, 80)}`);
});
await step('API: cardápio público responde com pratos', async () => {
    const res = await http('/api/v1/menu');
    expect(res.status === 200 && res.json?.meals?.length > 0, `status ${res.status}, pratos ${res.json?.meals?.length ?? 0}`);
    return `${res.json.meals.length} prato(s), ${res.json.drinks?.length ?? 0} bebida(s)`;
});
const pix = await step('API: disponibilidade do PIX online (informativo)', async () => {
    const res = await http('/api/v1/payments/availability');
    expect(res.status === 200 && typeof res.json?.onlineAvailable === 'boolean', `status ${res.status}`);
    return `onlineAvailable=${res.json.onlineAvailable}`;
});
await step('API: rotas da cozinha e do admin exigem token', async () => {
    for (const path of ['/api/v1/kitchen/orders', '/api/v1/admin/users']) {
        const res = await http(path);
        expect(res.status === 401, `${path} respondeu ${res.status}`);
    }
});
await step('API: documentação OpenAPI e actuator extra fechados', async () => {
    for (const path of ['/v3/api-docs', '/swagger-ui/index.html', '/actuator/env']) {
        const res = await http(path);
        expect(res.status === 401 || res.status === 403 || res.status === 404, `${path} respondeu ${res.status}`);
    }
}, { skipIf: amb.perfilProd ? undefined : 'ambiente sem o perfil prod (Swagger aberto de propósito)' });
await step('API: cabeçalhos de segurança', async () => {
    const res = await http('/api/v1/menu');
    expect(res.headers.get('x-content-type-options') === 'nosniff', 'sem nosniff');
    expect(res.headers.get('x-frame-options') === 'DENY', 'sem X-Frame-Options DENY');
});
await step('API: CORS só para a origem do Customer App', async () => {
    const ok = await http('/api/v1/menu', { method: 'OPTIONS', headers: { Origin: amb.origemCors, 'Access-Control-Request-Method': 'GET' } });
    expect(ok.headers.get('access-control-allow-origin') === amb.origemCors, `origem do app recusada (${ok.status})`);
    const evil = await http('/api/v1/menu', { method: 'OPTIONS', headers: { Origin: 'https://evil.example', 'Access-Control-Request-Method': 'GET' } });
    expect(!evil.headers.get('access-control-allow-origin'), 'origem desconhecida aceita');
});
await step('WebSocket: CONNECT anônimo aceito e assinatura da cozinha recusada', async () => {
    const anon = await stomp(wsUrl, {}, '/topic/kitchen-orders');
    expect(anon.frames.includes('CONNECTED'), `sem CONNECTED (${anon.frames.join(',') || 'nada'})`);
    expect(anon.frames.includes('ERROR') || anon.closed, 'cozinha assinada sem token');
});

for (const [app, url] of Object.entries(amb.frontends)) {
    await step(`Frontend ${app}: acessível, com CSP${amb.exigirCabecalhosDosSites ? ' e proteção contra clickjacking' : ''}`, async () => {
        const res = await http(url, { base: '' });
        expect(res.status === 200, `status ${res.status}`);
        expect(/http-equiv="Content-Security-Policy"/.test(res.text), 'sem meta CSP');
        if (amb.exigirCabecalhosDosSites) {
            const csp = res.headers.get('content-security-policy') ?? '';
            expect(/frame-ancestors 'none'/.test(csp) || res.headers.get('x-frame-options') === 'DENY',
                'sem frame-ancestors/X-Frame-Options (configurar os headers do Static Site)');
        }
    });
}

await step('AWS: webhook da OpenPix recusa requisição sem assinatura (401)', async () => {
    const res = await http(process.env.WEBHOOK_URL, { method: 'POST', body: { event: 'OPENPIX:CHARGE_COMPLETED' }, base: '' });
    expect(res.status === 401, `respondeu ${res.status} (esperado 401: Lambda com chave pública configurada)`);
}, { skipIf: process.env.WEBHOOK_URL ? undefined : 'defina WEBHOOK_URL (saída WebhookUrl do sam deploy)' });

function queueDepth(url) {
    const out = execFileSync('aws', ['sqs', 'get-queue-attributes', '--queue-url', url, '--attribute-names',
        'ApproximateNumberOfMessages', 'ApproximateNumberOfMessagesNotVisible', '--output', 'json'], { encoding: 'utf8' });
    const a = JSON.parse(out).Attributes;
    return Number(a.ApproximateNumberOfMessages) + Number(a.ApproximateNumberOfMessagesNotVisible);
}
await step('AWS: fila principal acessível (somente leitura)', async () => `mensagens=${queueDepth(process.env.SQS_QUEUE_URL)}`,
    { skipIf: process.env.SQS_QUEUE_URL ? undefined : 'defina SQS_QUEUE_URL e autentique a AWS CLI' });
await step('AWS: DLQ vazia', async () => {
    const depth = queueDepth(process.env.SQS_DLQ_URL);
    expect(depth === 0, `${depth} mensagem(ns) na DLQ: investigar antes de qualquer redrive`);
}, { skipIf: process.env.SQS_DLQ_URL ? undefined : 'defina SQS_DLQ_URL e autentique a AWS CLI' });

await step('Meta: verificação do webhook do WhatsApp devolve o desafio', async () => {
    const challenge = String(Date.now());
    const qs = new URLSearchParams({ 'hub.mode': 'subscribe', 'hub.verify_token': process.env.WHATSAPP_VERIFY_TOKEN, 'hub.challenge': challenge });
    const res = await http(`/webhooks/whatsapp?${qs}`);
    expect(res.status === 200 && res.text.trim() === challenge, `status ${res.status}`);
}, { skipIf: process.env.WHATSAPP_VERIFY_TOKEN ? undefined : 'defina WHATSAPP_VERIFY_TOKEN' });

let token;
await step('Cozinha: login e lista de pedidos ativos', async () => {
    const login = await http('/api/v1/auth/login', { method: 'POST', body: { email: process.env.KITCHEN_EMAIL, password: process.env.KITCHEN_PASSWORD } });
    expect(login.status === 200 && login.json?.token, `login respondeu ${login.status}`);
    token = login.json.token;
    const orders = await http('/api/v1/kitchen/orders', { token });
    expect(orders.status === 200, `pedidos ativos: ${orders.status}`);
    const ws = await stomp(wsUrl, { Authorization: `Bearer ${token}` }, '/topic/kitchen-orders');
    expect(ws.frames.includes('CONNECTED') && !ws.frames.includes('ERROR'), 'WebSocket autenticado recusado');
    return `${orders.json.length} pedido(s) ativo(s); WebSocket autenticado OK`;
}, { skipIf: process.env.KITCHEN_EMAIL && process.env.KITCHEN_PASSWORD ? undefined : 'defina KITCHEN_EMAIL e KITCHEN_PASSWORD' });

// ---------- escritas opt-in ----------
async function testOrder({ online }) {
    const menu = (await http('/api/v1/menu')).json;
    const meal = menu.meals[0];
    let sideDishId;
    if (meal.requiresSideDish) sideDishId = (await http('/api/v1/side-dishes')).json?.[0]?.id;
    const phone = process.env.TELEFONE_EQUIPE;
    const body = {
        customerName: 'TESTE HOMOLOGACAO', mealId: meal.id, sideDishId, drinkIds: [], pickupTime: '15:00',
        orderType: phone ? 'TAKEAWAY' : 'DINE_IN', needsDisposableCutlery: false,
        paymentMethod: online ? 'PIX' : 'CASH', paymentMode: online ? 'ONLINE' : 'AT_COUNTER',
        observation: 'Pedido de teste da homologação. Não preparar.',
        ...(phone ? { phoneNumber: phone, whatsappOptIn: true, whatsappConsentTextVersion: 'v1' } : {}),
    };
    const res = await http('/api/v1/orders', { method: 'POST', body, headers: { 'Idempotency-Key': randomUUID() } });
    expect(res.status === 201, `pedido respondeu ${res.status} ${res.json?.message ?? ''}`);
    return res.json;
}

let counterOrder;
await step('Escrita: pedido de balcão de teste chega à cozinha', async () => {
    counterOrder = await testOrder({ online: false });
    expect(counterOrder.status === 'RECEIVED', `status ${counterOrder.status}`);
    return `pedido ${counterOrder.orderCode}`;
}, { skipIf: flag('--pedido-balcao') ? undefined : 'opcional: --pedido-balcao' });

await step('Escrita: cozinha leva o pedido de teste a READY (e aviso de WhatsApp se TELEFONE_EQUIPE)', async () => {
    for (const newStatus of ['PREPARING', 'READY']) {
        const res = await http(`/api/v1/kitchen/orders/${counterOrder.orderCode}/status`, { method: 'PATCH', token, body: { newStatus } });
        expect(res.status === 200, `${newStatus}: ${res.status}`);
    }
    if (process.env.TELEFONE_EQUIPE) {
        const res = await http(`/api/v1/orders/${counterOrder.orderCode}/whatsapp-ready-message`, { method: 'POST', token });
        expect(res.status === 204, `aviso de WhatsApp: ${res.status} ${res.json?.message ?? ''}`);
        return 'READY e aviso aceito pela API da Meta (confira o recebimento no celular da equipe)';
    }
    return 'READY';
}, { skipIf: !flag('--fluxo-cozinha') ? 'opcional: --fluxo-cozinha' : (!counterOrder || !token) ? 'exige --pedido-balcao e login da cozinha' : undefined });

await step('Escrita (sandbox): pedido online e cobrança PIX Copia e Cola', async () => {
    expect(pix?.includes('onlineAvailable=true'), 'PIX online indisponível no backend (PAYMENT_PROVIDER/APP_PAYMENT_ONLINE_CREATION_ENABLED)');
    const order = await testOrder({ online: true });
    const payment = await http(`/api/v1/orders/${order.orderCode}/payment`, { method: 'POST' });
    expect([200, 201].includes(payment.status), `cobrança: ${payment.status} ${payment.json?.message ?? ''}`);
    expect(payment.json.copyPaste?.startsWith('000201') && !payment.json.checkoutUrl, 'sem Copia e Cola ou com redirecionamento');
    console.log(`\nPIX Copia e Cola do SANDBOX (pedido ${order.orderCode}), para pagar no simulador da OpenPix:\n${payment.json.copyPaste}\n`);
    return `pedido ${order.orderCode}; pague no sandbox e acompanhe na cozinha`;
}, { skipIf: flag('--cobranca-pix') ? undefined : 'opcional: --cobranca-pix (somente sandbox)' });

// ---------- resumo ----------
const width = Math.max(...results.map((r) => r.name.length));
for (const r of results) console.log(`${r.status.padEnd(6)} ${r.name.padEnd(width)}  ${r.detail}`);
const failed = results.filter((r) => r.status === 'FALHA').length;
console.log(`\n${results.filter((r) => r.status === 'OK').length} OK, ${failed} FALHA, ${results.filter((r) => r.status === 'PULADO').length} PULADO`);
const report = option('--relatorio');
if (report) writeFileSync(report, JSON.stringify({ ambiente: nome, quando: new Date().toISOString(), results }, null, 2));
process.exit(failed ? 1 : 0);
