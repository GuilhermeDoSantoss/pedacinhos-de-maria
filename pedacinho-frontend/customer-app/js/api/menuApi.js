import { CONFIG } from '../config.js';

/**
 * Tempo máximo de UMA tentativa de leitura do catálogo. O backend no Render gratuito dorme sem tráfego e a primeira
 * requisição pode ficar presa sem resposta enquanto ele acorda: sem limite, o fetch nunca termina e a tela fica em
 * "Carregando..." para sempre. Abortada, a tentativa vira um erro que a tela trata (nova tentativa ou mensagem).
 */
export const CATALOG_TIMEOUT_MS = 20_000;

/** Erro de leitura do catálogo; `retryable` indica falha transitória (tempo esgotado, rede, 502/503/504). */
export class CatalogRequestError extends Error {
    constructor(message, { retryable, status } = {}) {
        super(message);
        this.name = 'CatalogRequestError';
        this.retryable = Boolean(retryable);
        this.status = status;
    }
}

const TRANSIENT_STATUS = new Set([502, 503, 504]);

export async function fetchCatalogJson(path, label, { timeoutMs = CATALOG_TIMEOUT_MS, fetchImpl = fetch } = {}) {
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), timeoutMs);
    let response;
    try {
        response = await fetchImpl(`${CONFIG.API_BASE_URL}${path}`, { signal: controller.signal });
    } catch (err) {
        const timedOut = err?.name === 'AbortError';
        throw new CatalogRequestError(
            timedOut ? `Tempo esgotado ao carregar ${label}` : `Falha de conexão ao carregar ${label}`,
            { retryable: true });
    } finally {
        clearTimeout(timer);
    }
    if (!response.ok) {
        throw new CatalogRequestError(`Falha ao carregar ${label} (status ${response.status})`,
            { retryable: TRANSIENT_STATUS.has(response.status), status: response.status });
    }
    return response.json();
}

export function fetchMenu(options) {
    return fetchCatalogJson('/menu', 'cardápio', options);
}

export function fetchSideDishes(options) {
    return fetchCatalogJson('/side-dishes', 'acompanhamentos', options);
}

export function fetchDrinks(options) {
    return fetchCatalogJson('/drinks', 'bebidas', options);
}

export function fetchExtras(options) {
    return fetchCatalogJson('/extras', 'extras', options);
}
