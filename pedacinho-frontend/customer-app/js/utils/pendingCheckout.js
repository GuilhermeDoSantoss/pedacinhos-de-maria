/**
 * Guarda no aparelho só o código do pedido que está aguardando o PIX, para o cliente reencontrá-lo se a página
 * for recarregada ou reaberta. Nunca guarda dados pessoais, código PIX, valores nem credenciais. Expira sozinho.
 */
const KEY = 'pedacinho.pendingCheckout.v1';
const TTL_MS = 3 * 60 * 60 * 1000;
const ORDER_CODE_PATTERN = /^[A-Za-z0-9-]{4,32}$/;

function defaultStorage() {
    try {
        return globalThis.localStorage ?? null;
    } catch {
        return null;
    }
}

export function savePendingCheckout(orderCode, { storage = defaultStorage(), now = Date.now() } = {}) {
    if (!storage || typeof orderCode !== 'string' || !ORDER_CODE_PATTERN.test(orderCode)) return false;
    try {
        storage.setItem(KEY, JSON.stringify({ orderCode, savedAt: now }));
        return true;
    } catch {
        return false;
    }
}

/** O código guardado e ainda válido, ou null. Entradas inválidas ou vencidas são apagadas. */
export function loadPendingCheckout({ storage = defaultStorage(), now = Date.now(), ttlMs = TTL_MS } = {}) {
    if (!storage) return null;
    try {
        const raw = storage.getItem(KEY);
        if (!raw) return null;
        const value = JSON.parse(raw);
        const valid = value && typeof value.orderCode === 'string' && ORDER_CODE_PATTERN.test(value.orderCode)
            && Number.isFinite(value.savedAt) && value.savedAt <= now && now - value.savedAt <= ttlMs;
        if (!valid) {
            storage.removeItem(KEY);
            return null;
        }
        return value.orderCode;
    } catch {
        return null;
    }
}

export function clearPendingCheckout({ storage = defaultStorage() } = {}) {
    try {
        storage?.removeItem(KEY);
    } catch {
        // sem armazenamento disponível: nada a limpar
    }
}
