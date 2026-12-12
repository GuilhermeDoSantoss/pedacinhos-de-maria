import { CONFIG } from './config.js';
import { authHeader } from './session.js';

/**
 * `status` é o código HTTP; 0 quando NÃO houve resposta (falha de rede ou tempo esgotado, este com
 * `timeout === true`). Com status 0 ou 5xx numa aprovação/rejeição o resultado é INDETERMINADO: o backend pode
 * ter aplicado a ação. Nada aqui repete uma chamada sozinho.
 */
export class AdminApiError extends Error {
    constructor(status, body) {
        super((body && body.message) || 'Erro ao comunicar com o servidor');
        this.status = status;
    }
}

/** Limite de tempo de cada chamada administrativa, em um só lugar (o login tem o seu, de 10 s, em authApi.js). */
export const REQUEST_TIMEOUTS_MS = Object.freeze({
    listUsers: 15_000,
    userAction: 15_000,
});

/**
 * Faz a chamada com limite de tempo. Ao expirar, cancela a requisição (AbortController) e descarta a resposta
 * que chegar depois. O timer é limpo em sucesso, erro e cancelamento. O texto do navegador nunca é repassado.
 */
async function request(url, options, timeoutMs) {
    const controller = new AbortController();
    let timer;
    const expired = new Promise((resolve, reject) => {
        timer = setTimeout(() => {
            controller.abort();
            const error = new AdminApiError(0, { message: 'O servidor demorou para responder.' });
            error.timeout = true;
            reject(error);
        }, timeoutMs);
    });
    const exchange = (async () => {
        let response;
        try {
            response = await fetch(url, { ...options, signal: controller.signal });
        } catch {
            throw new AdminApiError(0, { message: 'Não foi possível conectar ao servidor.' });
        }
        return handleResponse(response);
    })();
    exchange.catch(() => {}); // se o limite vencer primeiro, a falha tardia desta chamada não fica sem tratamento
    try {
        return await Promise.race([exchange, expired]);
    } finally {
        clearTimeout(timer);
    }
}

/** status: 'PENDING' | 'APPROVED' | 'REJECTED' | null (null = todos). */
export function fetchUsers(status) {
    const url = new URL(`${CONFIG.API_BASE_URL}/admin/users`);
    if (status) url.searchParams.set('status', status);

    return request(url, { headers: { ...authHeader() } }, REQUEST_TIMEOUTS_MS.listUsers);
}

export function approveUser(id) {
    return request(`${CONFIG.API_BASE_URL}/admin/users/${encodeURIComponent(id)}/approve`, {
        method: 'PATCH',
        headers: { ...authHeader() },
    }, REQUEST_TIMEOUTS_MS.userAction);
}

export function rejectUser(id) {
    return request(`${CONFIG.API_BASE_URL}/admin/users/${encodeURIComponent(id)}/reject`, {
        method: 'PATCH',
        headers: { ...authHeader() },
    }, REQUEST_TIMEOUTS_MS.userAction);
}

async function handleResponse(response) {
    const body = await safeJson(response);
    if (!response.ok) {
        throw new AdminApiError(response.status, body);
    }
    return body;
}

async function safeJson(response) {
    try {
        return await response.json();
    } catch {
        return null;
    }
}