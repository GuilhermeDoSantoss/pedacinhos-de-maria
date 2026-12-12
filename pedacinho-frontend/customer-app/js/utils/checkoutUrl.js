const TRUSTED_CHECKOUT_DOMAINS = ['mercadopago.com.br', 'mercadopago.com'];

/**
 * O checkout_url vem do backend, mas o cliente só é redirecionado a um endereço https de um domínio do Mercado
 * Pago, sem credenciais embutidas e sem porta fora do padrão: nunca a um endereço qualquer.
 */
export function isSafeCheckoutUrl(value) {
    if (typeof value !== 'string' || value.trim() === '') return false;
    let url;
    try {
        url = new URL(value);
    } catch {
        return false;
    }
    const host = url.hostname.toLowerCase();
    const trustedHost = TRUSTED_CHECKOUT_DOMAINS.some((domain) => host === domain || host.endsWith(`.${domain}`));
    return url.protocol === 'https:' && trustedHost && url.username === '' && url.password === ''
        && (url.port === '' || url.port === '443');
}

/** Leva o navegador ao checkout; devolve false (sem navegar) se o endereço não for seguro. */
export function openCheckout(value, location = window.location) {
    if (!isSafeCheckoutUrl(value)) return false;
    location.assign(value);
    return true;
}
