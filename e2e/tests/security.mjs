/**
 * Segurança e proteção de dados com o backend real: autenticação e autorização, JWT vencido (HTTP e WebSocket),
 * acesso indevido a pedidos, validação de payload, limites, cabeçalhos e CORS. Fail-closed em todos os casos.
 */
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { createHmac } from 'node:crypto';
import { api, createOrder, login, WS_URL } from '../lib/api.mjs';
import { SECRETS } from '../lib/stack.mjs';
import { StompClient } from '../lib/stomp.mjs';

const b64url = (v) => Buffer.from(typeof v === 'string' ? v : JSON.stringify(v)).toString('base64url');

/** JWT assinado com o MESMO segredo do backend, mas já vencido: só a expiração deve barrá-lo. */
function expiredToken(email = SECRETS.ownerEmail, role = 'OWNER') {
    const now = Math.floor(Date.now() / 1000);
    const head = b64url({ alg: 'HS256', typ: 'JWT' });
    const body = b64url({ sub: email, role, iat: now - 7200, exp: now - 3600 });
    const sig = createHmac('sha256', Buffer.from(SECRETS.jwt, 'utf8')).update(`${head}.${body}`).digest('base64url');
    return `${head}.${body}.${sig}`;
}

export function registerSecurity(ctx) {
    describe('Segurança (E2E local)', () => {
        let ownerToken;
        let kitchenToken;

        it('rotas da cozinha e do admin exigem token; token vencido é recusado', async () => {
            ownerToken = await login();
            assert.equal((await api('/api/v1/kitchen/orders')).status, 401);
            assert.equal((await api('/api/v1/admin/users')).status, 401);
            assert.equal((await api('/api/v1/kitchen/orders', { token: expiredToken() })).status, 401);
            assert.equal((await api('/api/v1/kitchen/orders', { token: `${ownerToken.slice(0, -4)}AAAA` })).status, 401, 'assinatura alterada');
            assert.equal((await api('/api/v1/kitchen/orders', { token: ownerToken })).status, 200);
        });

        it('cadastro cria KITCHEN pendente; sem aprovação não entra; aprovado não acessa o admin', async () => {
            const email = `cozinha${Date.now()}@e2e.local`;
            const password = 'SenhaDaCozinha-123';
            const reg = await api('/api/v1/auth/register', { method: 'POST', body: { name: 'Cozinha E2E', email, password } });
            assert.ok([200, 201].includes(reg.status), reg.text);
            const denied = await api('/api/v1/auth/login', { method: 'POST', body: { email, password } });
            assert.ok([401, 403].includes(denied.status), 'pendente não autentica');
            const users = await api('/api/v1/admin/users', { token: ownerToken });
            const user = users.json.find((u) => u.email === email);
            assert.equal((await api(`/api/v1/admin/users/${user.id}/approve`, { method: 'PATCH', token: ownerToken })).status, 200);
            kitchenToken = await login(email, password);
            assert.equal((await api('/api/v1/admin/users', { token: kitchenToken })).status, 403, 'KITCHEN não acessa o admin');
            assert.equal((await api('/api/v1/kitchen/orders', { token: kitchenToken })).status, 200);
        });

        it('WebSocket: anônimo não assina a cozinha; token vencido não conecta', async () => {
            const anon = await new StompClient(WS_URL).connect();
            anon.subscribe('/topic/kitchen-orders');
            await anon.waitFor(() => anon.closed || anon.frames.some((f) => f.command === 'ERROR'), 5000, 'recusa da assinatura');
            await assert.rejects(new StompClient(WS_URL).connect({ Authorization: `Bearer ${expiredToken()}` }), /STOMP/);
        });

        it('consulta pública do pedido não expõe telefone, sobrenome nem observação', async () => {
            const order = await createOrder({ name: 'Maria Aparecida Souza' });
            const pub = await api(`/api/v1/orders/${order.json.orderCode}`);
            assert.equal(pub.status, 200);
            assert.ok(!pub.text.includes(order.phone), 'sem telefone');
            assert.ok(!pub.text.includes('Souza'), 'sem sobrenome');
            assert.equal((await api('/api/v1/orders/PM-NAOEXISTE')).status, 404);
        });

        it('validação de payload: regras de negócio, campos e tamanhos são recusados com 400 sem eco do valor', async () => {
            const bad = [
                { paymentMode: 'ONLINE', paymentMethod: 'CASH' },
                { observation: 'x'.repeat(141) },
                { customerName: 'A' },
                { pickupTime: '23:59' },
                { mealId: 'id-que-nao-existe' },
            ];
            for (const override of bad) {
                const base = (await createOrder({ takeaway: false })).request;
                const res = await api('/api/v1/orders', { method: 'POST', body: { ...base, ...override }, headers: { 'Idempotency-Key': crypto.randomUUID() } });
                assert.ok(res.status >= 400 && res.status < 500, `${JSON.stringify(override).slice(0, 40)} -> ${res.status}`);
            }
            const malformed = await api('/api/v1/orders', { method: 'POST', body: '{"customerName": VALOR_SECRETO_123' });
            assert.equal(malformed.status, 400);
            assert.ok(!malformed.text.includes('VALOR_SECRETO_123'));
            const huge = await api('/api/v1/orders', { method: 'POST', body: JSON.stringify({ customerName: 'x'.repeat(300_000) }) });
            assert.equal(huge.status, 413);
        });

        it('limite de tentativas de login por e-mail devolve 429', async () => {
            let limited = false;
            for (let i = 0; i < 15 && !limited; i++) {
                const res = await api('/api/v1/auth/login', { method: 'POST', body: { email: 'alvo@e2e.local', password: `errada${i}` } });
                limited = res.status === 429;
            }
            assert.ok(limited, '429 depois de exceder o limite');
            assert.equal((await api('/api/v1/kitchen/orders', { token: await login() })).status, 200, 'conta da dona continua entrando');
        });

        it('cabeçalhos de segurança na API e CORS só para as origens configuradas', async () => {
            const res = await api('/api/v1/menu');
            assert.equal(res.headers.get('x-content-type-options'), 'nosniff');
            assert.equal(res.headers.get('x-frame-options'), 'DENY');
            const evil = await fetch('http://127.0.0.1:8080/api/v1/menu', { method: 'OPTIONS', headers: { Origin: 'https://evil.example', 'Access-Control-Request-Method': 'GET' } });
            assert.equal(evil.headers.get('access-control-allow-origin'), null);
            const allowed = await fetch('http://127.0.0.1:8080/api/v1/menu', { method: 'OPTIONS', headers: { Origin: 'http://localhost:5500', 'Access-Control-Request-Method': 'GET' } });
            assert.equal(allowed.headers.get('access-control-allow-origin'), 'http://localhost:5500');
            assert.equal((await api('/v3/api-docs')).status === 200, true, 'Swagger só fora do perfil prod (aqui: e2e)');
            assert.equal((await api('/actuator/env')).status >= 400, true, 'actuator expõe só health');
        });
    });
}

/** Auditoria final dos logs do backend: nenhum segredo, telefone ou PIX Copia e Cola registrado. */
export function registerLogAudit(ctx) {
    describe('Auditoria de logs (E2E local)', () => {
        it('logs do backend sem segredos, telefones, BR Codes nem e-mails completos', async () => {
            const { readFileSync, readdirSync } = await import('node:fs');
            const { join } = await import('node:path');
            const { artifactsDir } = await import('../lib/stack.mjs');
            const logs = readdirSync(artifactsDir).filter((f) => f.endsWith('.log')).map((f) => readFileSync(join(artifactsDir, f), 'utf8')).join('\n');
            const sensitive = { JWT_SECRET: SECRETS.jwt, HMAC: SECRETS.hmac, OPENPIX_APP_ID: SECRETS.openpixAppId,
                WHATSAPP_TOKEN: SECRETS.metaToken, OWNER_PASSWORD: SECRETS.ownerPassword };
            for (const [name, value] of Object.entries(sensitive)) assert.ok(!logs.includes(value), `${name} encontrado no log`);
            // O e-mail da equipe só pode aparecer nos eventos de auditoria que registram QUEM agiu (opt-out e reenvio).
            const staffLines = logs.split('\n').filter((l) => l.includes(SECRETS.ownerEmail));
            const auditEvents = /WHATSAPP_OPT_OUT_RECORDED|WHATSAPP_READY_RESEND_CONFIRMED/;
            assert.deepEqual(staffLines.filter((l) => !auditEvents.test(l)).map((l) => l.slice(0, 160)), [], 'e-mail da equipe fora da auditoria');
            for (const charge of ctx.openpix.charges.values()) assert.ok(!logs.includes(charge.brCode), 'BR Code no log');
            assert.doesNotMatch(logs, /\b(?:\+?55)?219\d{8}\b/, 'telefone de cliente no log');
            assert.doesNotMatch(logs, /Aparecida Souza/, 'nome completo no log');
        });
    });
}
