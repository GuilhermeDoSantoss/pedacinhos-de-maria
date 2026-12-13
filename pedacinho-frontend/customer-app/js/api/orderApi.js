import { CONFIG } from '../config.js';

/**
 * Erro de API com o campo `apiError` anexado — carrega o ApiError real
 * devolvido pelo backend (message, fieldErrors) para a UI decidir como
 * exibir, em vez de perder essa informação num Error genérico.
 */
export class ApiRequestError extends Error {
    constructor(apiError, status = 0) {
        super(apiError.message);
        this.apiError = apiError;
        this.status = status;
    }
}

async function parseOrThrow(response) {
    if (!response.ok) {
        const apiError = await response.json().catch(() => ({ message: `Erro ${response.status}` }));
        throw new ApiRequestError(apiError, response.status);
    }
    return response.json();
}

export async function fetchPickupTimePolicy() {
    const response = await fetch(`${CONFIG.API_BASE_URL}/orders/pickup-time-policy`);
    if (!response.ok) {
        throw new Error(`Falha ao carregar política de horário (status ${response.status})`);
    }
    return response.json();
}

const AVAILABILITY_TIMEOUT_MS = 5_000;

/**
 * Pergunta ao backend se o pagamento online pode ser oferecido. Só "available" quando a resposta é 200 com
 * onlineAvailable exatamente true; qualquer outra coisa (false, erro HTTP, JSON inesperado, rede, tempo esgotado)
 * nunca habilita o PIX.
 */
export async function fetchPaymentAvailability() {
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), AVAILABILITY_TIMEOUT_MS);
    try {
        const response = await fetch(`${CONFIG.API_BASE_URL}/payments/availability`, {
            signal: controller.signal,
            cache: 'no-store',
        });
        if (!response.ok) return 'unknown';
        const body = await response.json();
        if (body?.onlineAvailable === true) return 'available';
        if (body?.onlineAvailable === false) return 'unavailable';
        return 'unknown';
    } catch {
        return 'unknown';
    } finally {
        clearTimeout(timer);
    }
}

/**
 * Envia o pedido, com tempo limite. `idempotencyKey` identifica a tentativa: repetir o envio com a mesma chave
 * (novo toque depois de uma falha ou do tempo esgotado) devolve o mesmo pedido, nunca cria outro.
 */
export function createOrder(payload, idempotencyKey) {
    const headers = { 'Content-Type': 'application/json' };
    if (idempotencyKey) headers['Idempotency-Key'] = idempotencyKey;
    return requestWithTimeout('/orders', 'POST', CREATE_ORDER_TIMEOUT_MS, { headers, body: JSON.stringify(payload) });
}

/**
 * A requisição não respondeu dentro do limite. NÃO diz nada sobre o pedido nem sobre o pagamento: a cobrança pode
 * ter sido criada (ou paga) e só a resposta ter se perdido. Quem recebe este erro consulta o backend; nunca presume.
 */
export class RequestTimeoutError extends Error {
    constructor() {
        super('Tempo de resposta esgotado');
    }
}

// Limites das chamadas de pagamento. O backend espera o provedor por até 15 s (5 s de conexão + 10 s de leitura).
// Criar: o dobro disso. Consultar (que também reconcilia com o provedor): 15 s mais uma folga de rede.
// Não cobrem o servidor acordando do zero (cerca de 90 s): nesse caso a chamada termina aqui e o cliente
// consulta de novo, em vez de olhar para uma tela parada por um minuto e meio.
const CREATE_PAYMENT_TIMEOUT_MS = 30_000;
const FETCH_PAYMENT_TIMEOUT_MS = 20_000;
// Ler o pedido é só uma leitura no banco, sem chamada ao provedor: 15 s já é folga larga para rede móvel.
const FETCH_ORDER_TIMEOUT_MS = 15_000;
// Criar o pedido é uma gravação no banco. No limite o cliente pode tocar de novo: a chave da tentativa evita o pedido em dobro.
const CREATE_ORDER_TIMEOUT_MS = 30_000;

/**
 * Chamada com tempo limite, incluindo a leitura do corpo. No limite, cancela a requisição e rejeita
 * com RequestTimeoutError; falha de rede e resposta HTTP de erro continuam chegando como antes. O timer é sempre
 * liberado, e a resposta que chegar depois do limite é descartada.
 */
async function requestWithTimeout(path, method, timeoutMs, init = {}) {
    const controller = new AbortController();
    let timer;
    const timeout = new Promise((_, reject) => {
        timer = setTimeout(() => {
            controller.abort();
            reject(new RequestTimeoutError());
        }, timeoutMs);
    });
    const call = fetch(`${CONFIG.API_BASE_URL}${path}`, {
        ...init,
        method,
        signal: controller.signal,
    }).then(parseOrThrow);
    call.catch(() => {}); // se o limite vencer primeiro, a falha tardia da chamada não fica sem tratamento
    try {
        return await Promise.race([call, timeout]);
    } finally {
        clearTimeout(timer);
    }
}

/** Cria (ou devolve) a cobrança PIX do pedido online. O valor é sempre o do backend. */
export function createPayment(orderCode) {
    return requestWithTimeout(`/orders/${encodeURIComponent(orderCode)}/payment`, 'POST', CREATE_PAYMENT_TIMEOUT_MS);
}

/** Consulta o pagamento mais recente do pedido (polling); o backend também o reconcilia com o provedor. */
export function fetchPayment(orderCode) {
    return requestWithTimeout(`/orders/${encodeURIComponent(orderCode)}/payment`, 'GET', FETCH_PAYMENT_TIMEOUT_MS);
}

/** Lê o pedido (retomada ao recarregar a página e confirmação depois do pagamento). */
export function fetchOrder(orderCode) {
    return requestWithTimeout(`/orders/${encodeURIComponent(orderCode)}`, 'GET', FETCH_ORDER_TIMEOUT_MS);
}
