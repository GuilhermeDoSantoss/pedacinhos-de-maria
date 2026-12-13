/** Chamadas HTTP reais ao backend do E2E e utilitários de espera. */
import { createHmac, randomUUID } from 'node:crypto';
import { PORTS, SECRETS } from './stack.mjs';

export const BASE = `http://127.0.0.1:${PORTS.backend}`;
export const WS_URL = `ws://127.0.0.1:${PORTS.backend}/ws`;

export async function api(path, { method = 'GET', body, token, headers = {}, base = BASE } = {}) {
    const res = await fetch(`${base}${path}`, {
        method,
        headers: {
            ...(body !== undefined ? { 'content-type': 'application/json' } : {}),
            ...(token ? { authorization: `Bearer ${token}` } : {}),
            ...headers,
        },
        body: body === undefined ? undefined : (typeof body === 'string' ? body : JSON.stringify(body)),
    });
    const text = await res.text();
    let json;
    try { json = text ? JSON.parse(text) : undefined; } catch { json = undefined; }
    return { status: res.status, json, text, headers: res.headers };
}

export async function waitFor(check, { timeoutMs = 20_000, intervalMs = 250, label = 'condição' } = {}) {
    const deadline = Date.now() + timeoutMs;
    let last;
    while (Date.now() < deadline) {
        last = await check();
        if (last) return last;
        await new Promise((r) => setTimeout(r, intervalMs));
    }
    throw new Error(`tempo esgotado esperando ${label}`);
}

let catalog;
export async function catalogIds() {
    if (!catalog) {
        const { json } = await api('/api/v1/menu');
        const sides = await api('/api/v1/side-dishes');
        catalog = { mealId: json.meals[0].id, sideDishId: sides.json?.[0]?.id, drinkId: json.drinks?.[0]?.id };
    }
    return catalog;
}

let phoneSeq = 0;
/** Telefone fictício, único por pedido (DDD 21, celular). Nunca é um número real: o WhatsApp é simulado. */
export function fakePhone() {
    phoneSeq += 1;
    return `2199${String(1000000 + phoneSeq).slice(-7)}`;
}

/** Pedido mínimo válido. Retirada às 15:15: o relógio da política de retirada está em 11:00–14:00 durante o E2E. */
export async function createOrder({ mode = 'ONLINE', method = 'PIX', takeaway = true, optIn = true, name = 'Cliente Teste', idempotencyKey } = {}) {
    const { mealId, sideDishId, drinkId } = await catalogIds();
    const phone = takeaway ? fakePhone() : undefined;
    const body = {
        customerName: name,
        mealId,
        sideDishId,
        drinkIds: drinkId ? [drinkId] : [],
        pickupTime: '15:15',
        orderType: takeaway ? 'TAKEAWAY' : 'DINE_IN',
        needsDisposableCutlery: false,
        paymentMethod: method,
        paymentMode: mode,
        ...(takeaway ? { phoneNumber: phone, whatsappOptIn: optIn, whatsappConsentTextVersion: 'v1' } : {}),
    };
    const res = await api('/api/v1/orders', { method: 'POST', body, headers: { 'Idempotency-Key': idempotencyKey ?? randomUUID() } });
    return { ...res, phone, request: body };
}

export async function login(email = SECRETS.ownerEmail, password = SECRETS.ownerPassword) {
    const res = await api('/api/v1/auth/login', { method: 'POST', body: { email, password } });
    if (res.status !== 200) throw new Error(`login falhou: ${res.status}`);
    return res.json.token ?? res.json.accessToken;
}

export function hmacHeaders(rawBody, { secret = SECRETS.hmac, timestamp = Math.floor(Date.now() / 1000) } = {}) {
    const signature = createHmac('sha256', secret).update(`${timestamp}.${rawBody}`).digest('hex');
    return { 'X-Signature': signature, 'X-Timestamp': String(timestamp) };
}

/** Envia o webhook da OpenPix simulada para o "API Gateway" local, que chama a Lambda de webhook real. */
export async function postWebhook(gatewayUrl, { body, signature }) {
    const res = await fetch(gatewayUrl, {
        method: 'POST',
        headers: { 'content-type': 'application/json', ...(signature !== undefined ? { 'x-webhook-signature': signature } : {}) },
        body,
    });
    return res.status;
}
