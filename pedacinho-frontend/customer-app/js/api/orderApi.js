import { CONFIG } from '../config.js';

/**
 * Erro de API com o campo `apiError` anexado — carrega o ApiError real
 * devolvido pelo backend (message, fieldErrors) para a UI decidir como
 * exibir, em vez de perder essa informação num Error genérico.
 */
export class ApiRequestError extends Error {
    constructor(apiError) {
        super(apiError.message);
        this.apiError = apiError;
    }
}

async function parseOrThrow(response) {
    if (!response.ok) {
        const apiError = await response.json().catch(() => ({ message: `Erro ${response.status}` }));
        throw new ApiRequestError(apiError);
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

export async function createOrder(payload) {
    const response = await fetch(`${CONFIG.API_BASE_URL}/orders`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(payload),
    });
    return parseOrThrow(response);
}

export async function fetchOrder(orderCode) {
    return parseOrThrow(await fetch(`${CONFIG.API_BASE_URL}/orders/${encodeURIComponent(orderCode)}`));
}

/** Cria (ou devolve) a cobrança PIX do pedido online. O valor é sempre o do backend. */
export async function createPayment(orderCode) {
    const response = await fetch(`${CONFIG.API_BASE_URL}/orders/${encodeURIComponent(orderCode)}/payment`, {
        method: 'POST',
    });
    return parseOrThrow(response);
}

/** Consulta o pagamento mais recente do pedido (polling); o backend também o reconcilia com o provedor. */
export async function fetchPayment(orderCode) {
    return parseOrThrow(await fetch(`${CONFIG.API_BASE_URL}/orders/${encodeURIComponent(orderCode)}/payment`));
}
