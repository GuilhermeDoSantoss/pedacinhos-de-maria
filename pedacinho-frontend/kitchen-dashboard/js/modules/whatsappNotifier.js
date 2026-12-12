/**
 * Fluxo do aviso de "pedido pronto" por WhatsApp no Kitchen Dashboard, separado do DOM para ser simples de
 * entender e de testar. Regras:
 *
 *  - Nada é reenviado sozinho. Quando o backend responde 428 (pode já ter havido um envio), a tela pergunta
 *    ao funcionário; só uma resposta afirmativa dispara uma segunda chamada, com confirmResend=true, e ela
 *    nunca é repetida em laço.
 *  - Uma chamada por pedido por vez: cliques repetidos enquanto a anterior não terminou são ignorados.
 *  - "Aceito pelo WhatsApp" nunca é apresentado como "entregue": a API só confirma o aceite.
 *  - Falha de rede, timeout (504), 502 e 500 são tratados como resultado possivelmente já enviado.
 */

export const NOTICE_OK = 'Aviso aceito pelo WhatsApp. Isso não confirma que o cliente o recebeu.';
export const NOTICE_CANCELLED = 'Reenvio cancelado. Nada foi enviado.';

const POSSIBLY_SENT = 'A mensagem pode ter sido enviada; confira com o cliente antes de tentar novamente.';

/** Texto da pergunta de confirmação de reenvio (window.confirm). */
export function resendConfirmationText(orderCode) {
    return `Pedido ${orderCode}: o aviso por WhatsApp pode já ter sido enviado ao cliente `
        + '(aceito antes, resultado não confirmado ou envio interrompido).\n\n'
        + 'Confira com o cliente antes de repetir.\n\n'
        + 'Enviar o aviso de novo mesmo assim?';
}

/**
 * Traduz um erro de sendReadyWhatsAppMessage em { kind: 'error', text }. 401/403 não passam por aqui
 * (a sessão é tratada por handleAuthError).
 */
export function describeWhatsAppFailure(error) {
    const status = error?.status;
    const apiMessage = error?.apiMessage || null;

    if (status === undefined) {
        return { kind: 'error', text: `Sem resposta do servidor. ${POSSIBLY_SENT}` };
    }
    switch (status) {
        case 404:
            return { kind: 'error', text: 'Pedido não encontrado.' };
        case 409:
            return { kind: 'error', text: apiMessage
                || 'O aviso não pode ser enviado agora: o pedido não está pronto ou já há um envio em andamento.' };
        case 422:
            return { kind: 'error', text: apiMessage || 'Este pedido não tem telefone válido para o aviso.' };
        case 428:
            return { kind: 'error', text: apiMessage || 'É preciso confirmar o reenvio.' };
        case 500:
            return { kind: 'error', text: apiMessage || `Erro no servidor. ${POSSIBLY_SENT}` };
        case 503:
            // envio desativado neste ambiente: o backend recusa antes de tentar, então nada foi enviado
            return { kind: 'error', text: apiMessage || 'O envio por WhatsApp está desativado ou indisponível. Nada foi enviado.' };
        case 502:
        case 504:
            return { kind: 'error', text: apiMessage || `Não foi possível confirmar o envio. ${POSSIBLY_SENT}` };
        default:
            return { kind: 'error', text: `Não foi possível enviar o aviso (erro ${status}). Tente novamente.` };
    }
}

/**
 * @param {object} deps
 * @param {(orderCode: string, options: {confirmResend: boolean}) => Promise<void>} deps.send
 * @param {(orderCode: string) => (boolean|Promise<boolean>)} deps.askResendConfirmation  true = funcionário confirmou
 * @param {(orderCode: string, result: {kind: 'ok'|'info'|'error', text: string}) => void} deps.showResult
 * @param {(orderCode: string, busy: boolean) => void} deps.setBusy
 * @param {(error: Error) => boolean} deps.handleAuthError  true se era 401/403 e já foi tratado
 * @returns {(orderCode: string) => Promise<void>}
 */
export function createReadyNotifier({ send, askResendConfirmation, showResult, setBusy, handleAuthError }) {
    const inFlight = new Set();

    async function attempt(orderCode, confirmed) {
        try {
            await send(orderCode, { confirmResend: confirmed });
            showResult(orderCode, { kind: 'ok', text: NOTICE_OK });
        } catch (error) {
            if (handleAuthError(error)) return;

            if (!confirmed && error?.status === 428) {
                if ((await askResendConfirmation(orderCode)) === true) {
                    await attempt(orderCode, true);
                } else {
                    showResult(orderCode, { kind: 'info', text: NOTICE_CANCELLED });
                }
                return;
            }
            showResult(orderCode, describeWhatsAppFailure(error));
        }
    }

    return async function notifyReady(orderCode) {
        if (inFlight.has(orderCode)) return;
        inFlight.add(orderCode);
        setBusy(orderCode, true);
        try {
            await attempt(orderCode, false);
        } finally {
            inFlight.delete(orderCode);
            setBusy(orderCode, false);
        }
    };
}
