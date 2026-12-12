/**
 * Registro, pela equipe, de que o cliente não quer mais avisos por WhatsApp (opt-out), separado do DOM para ser
 * simples de entender e de testar. Regras:
 *
 *  - Só com confirmação explícita (resposta estritamente true); cancelar não chama a API.
 *  - Uma chamada por pedido por vez: cliques repetidos enquanto a anterior não terminou são ignorados.
 *  - Vale para o telefone do pedido em qualquer estado do pedido e não muda o pedido nem o pagamento.
 *    Não existe reativação pelo painel.
 *  - Sem resposta clara (500, 502, 503, 504, status inesperado ou falha de rede) o resultado é INCERTO: a tela
 *    nunca afirma que nada foi registrado, e repetir é seguro porque o registro no backend é idempotente.
 *  - Nada é escrito no console: código, telefone e token não vão para log.
 *
 * Os resultados têm a forma { kind: 'ok'|'info'|'error', text, recorded }, com recorded = true (registrado),
 * false (certamente não registrado) ou null (resultado incerto).
 */

export const OPT_OUT_OK = 'Recusa registrada: este telefone não receberá mais avisos por WhatsApp.';
export const OPT_OUT_CANCELLED = 'Registro cancelado. Nada foi alterado.';
export const OPT_OUT_INVALID_CODE = 'Informe um código de pedido válido (por exemplo, PM-ABCD2345).';
export const OPT_OUT_UNCERTAIN = 'Não foi possível confirmar o registro. Pode tentar de novo: repetir é seguro.';

/** Formato dos códigos atuais (OrderCodeGenerator: prefixo PM- e 8 símbolos sem caracteres ambíguos). */
const CURRENT_CODE = /^PM-[ABCDEFGHJKMNPQRSTUVWXYZ23456789]{8}$/i;
/** Mesmo contrato de OrderCodeGenerator.isWellFormedLookupCode, que também aceita códigos legados. */
const LOOKUP_CODE = /^[A-Za-z0-9_-]{1,32}$/;

/**
 * Código do pedido pronto para a URL, ou null se vazio ou fora do contrato. Tira espaços das pontas e põe em
 * maiúsculas só o formato atual: a busca no backend diferencia maiúsculas de minúsculas, então um código legado
 * fica como foi digitado.
 */
export function normalizeOrderCode(value) {
    if (typeof value !== 'string') return null;
    const trimmed = value.trim();
    if (CURRENT_CODE.test(trimmed)) return trimmed.toUpperCase();
    return LOOKUP_CODE.test(trimmed) ? trimmed : null;
}

/** Texto da pergunta de confirmação (window.confirm). */
export function optOutConfirmationText(orderCode) {
    return `Registrar que o cliente do pedido ${orderCode} não quer mais receber avisos por WhatsApp?\n\n`
        + 'Vale para todos os pedidos desse telefone e não pode ser desfeito pelo painel.\n\n'
        + 'Não altera o pedido nem o pagamento.';
}

/** Traduz um erro de revokeWhatsAppConsent em resultado para a tela. */
export function describeOptOutFailure(error) {
    switch (error?.status) {
        case 404:
            return { kind: 'error', text: 'Pedido não encontrado. Confira o código.', recorded: false };
        case 422:
            return { kind: 'error', text: error.apiMessage || 'Este pedido não tem telefone válido; não há o que registrar.',
                recorded: false };
        case 401:
        case 403:
            return { kind: 'error', text: 'Sessão expirada ou sem permissão. Entre novamente.', recorded: false };
        default:
            // 500 (mensagem genérica do backend), 502/503/504, status inesperado ou sem resposta: não dá para afirmar
            return { kind: 'error', text: OPT_OUT_UNCERTAIN, recorded: null };
    }
}

/**
 * @param {object} deps
 * @param {(orderCode: string) => Promise<void>} deps.revoke  chamada à API (revokeWhatsAppConsent)
 * @param {(orderCode: string) => (boolean|Promise<boolean>)} deps.askConfirmation  true = funcionário confirmou
 * @param {(orderCode: string|null, result: {kind: string, text: string, recorded: boolean|null}) => void} deps.showResult
 * @param {(orderCode: string, busy: boolean) => void} deps.setBusy
 * @param {(error: Error) => boolean} deps.handleAuthError  true se era 401/403 e já foi tratado
 * @returns {(rawOrderCode: string) => Promise<{kind: string, text: string, recorded: boolean|null}|null>}
 *          o resultado mostrado, ou null quando nada foi mostrado (clique repetido ou sessão tratada)
 */
export function createOptOutRecorder({ revoke, askConfirmation, showResult, setBusy, handleAuthError }) {
    const inFlight = new Set();

    function finish(orderCode, result) {
        const shown = { kind: result.kind, text: result.text, recorded: result.recorded };
        showResult(orderCode, shown);
        return shown;
    }

    async function attempt(orderCode) {
        if ((await askConfirmation(orderCode)) !== true) {
            return finish(orderCode, { kind: 'info', text: OPT_OUT_CANCELLED, recorded: false });
        }
        try {
            await revoke(orderCode);
        } catch (error) {
            if (handleAuthError(error)) return null;
            return finish(orderCode, describeOptOutFailure(error));
        }
        return finish(orderCode, { kind: 'ok', text: OPT_OUT_OK, recorded: true });
    }

    return async function recordOptOut(rawOrderCode) {
        const orderCode = normalizeOrderCode(rawOrderCode);
        if (orderCode === null) {
            return finish(null, { kind: 'error', text: OPT_OUT_INVALID_CODE, recorded: false });
        }
        if (inFlight.has(orderCode)) return null;
        inFlight.add(orderCode);
        setBusy(orderCode, true);
        try {
            return await attempt(orderCode);
        } finally {
            inFlight.delete(orderCode);
            setBusy(orderCode, false);
        }
    };
}
