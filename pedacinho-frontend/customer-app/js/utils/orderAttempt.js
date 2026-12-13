/**
 * Chave da tentativa de pedido (cabeçalho Idempotency-Key). Enquanto o conteúdo do pedido for o mesmo, a chave é a
 * mesma: se o envio falhar ou não responder e o cliente tocar de novo, o backend reconhece a tentativa e devolve o
 * pedido já criado em vez de criar outro. Se o cliente mudar algo no pedido, é outra tentativa e a chave muda.
 * Fica só na memória da página; nada é guardado no aparelho.
 */
let last = null;

function newKey() {
    const source = globalThis.crypto;
    if (typeof source?.randomUUID === 'function') return source.randomUUID();
    if (typeof source?.getRandomValues === 'function') {
        const bytes = source.getRandomValues(new Uint8Array(16));
        return Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('');
    }
    // Sem gerador seguro o pedido segue sem chave, como antes: o backend aceita, só não reconhece a repetição.
    return null;
}

export function attemptKeyFor(payload) {
    const body = JSON.stringify(payload);
    if (!last || last.body !== body) {
        last = { body, key: newKey() };
    }
    return last.key;
}

export function clearAttempt() {
    last = null;
}
