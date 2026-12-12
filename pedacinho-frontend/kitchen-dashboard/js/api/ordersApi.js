import { CONFIG } from '../config.js';
import { authHeader } from '../auth/session.js';
import { normalizeOrderCode } from '../modules/whatsappOptOut.js';

/**
 * Fase 3: /api/v1/kitchen/** deixou de ser público — precisa de JWT com
 * role KITCHEN/OWNER (ver SecurityConfig). `.status` no erro segue o mesmo
 * padrão já usado em sendReadyWhatsAppMessage, pra dashboard.js tratar
 * 401/403 de forma uniforme nos três endpoints.
 */
export async function fetchActiveOrders() {
    const response = await fetch(`${CONFIG.API_BASE_URL}/kitchen/orders`, {
        headers: { ...authHeader() },
    });

    if (!response.ok) {
        const error = new Error(`Falha ao carregar pedidos (status ${response.status})`);
        error.status = response.status;
        throw error;
    }

    return response.json();
}

/** Também protegido na Fase 3 — mesma role exigida acima. */
export async function updateOrderStatus(orderCode, newStatus) {
    const response = await fetch(`${CONFIG.API_BASE_URL}/kitchen/orders/${orderCode}/status`, {
        method: 'PATCH',
        headers: { 'Content-Type': 'application/json', ...authHeader() },
        body: JSON.stringify({ newStatus }),
    });

    if (!response.ok) {
        const apiError = await response.json().catch(() => null);
        const error = new Error(apiError?.message || 'Falha ao atualizar status do pedido');
        error.status = response.status;
        throw error;
    }

    return response.json();
}

/**
 * Dispara o aviso de "pedido pronto" por WhatsApp (POST .../whatsapp-ready-message, KITCHEN/OWNER).
 * Resolve em 204, que significa apenas que a API do WhatsApp ACEITOU a mensagem: não prova entrega nem leitura.
 *
 * `confirmResend: true` só deve ser enviado depois de o funcionário confirmar explicitamente: quando pode já
 * ter havido um envio (aceito antes, resultado não confirmado ou tentativa interrompida) o backend responde
 * 428 e só repete com essa confirmação. Os demais conflitos (pedido fora de READY, envio em andamento)
 * continuam 409.
 *
 * O erro lançado carrega `.status` (ausente em falha de rede: nesse caso o resultado é indeterminado) e
 * `.apiMessage` (texto devolvido pelo backend, quando houver) para a tela decidir o que mostrar.
 */
export async function sendReadyWhatsAppMessage(orderCode, { confirmResend = false } = {}) {
    const query = confirmResend ? '?confirmResend=true' : '';
    const response = await fetch(
        `${CONFIG.API_BASE_URL}/orders/${encodeURIComponent(orderCode)}/whatsapp-ready-message${query}`,
        {
            method: 'POST',
            headers: { ...authHeader() },
        }
    );

    if (!response.ok) {
        const apiError = await response.json().catch(() => null);
        const error = new Error(apiError?.message || 'Erro ao enviar mensagem');
        error.status = response.status;
        error.apiMessage = apiError?.message ?? null;
        throw error;
    }
}

/**
 * Registra que o cliente do pedido não quer mais avisos por WhatsApp (POST .../whatsapp-opt-out, KITCHEN/OWNER).
 * Vale para o telefone do pedido, em qualquer estado do pedido; não muda o pedido nem o pagamento. Resolve em 204,
 * inclusive quando o telefone já estava registrado (o backend é idempotente).
 *
 * O código é normalizado (normalizeOrderCode) antes de ir para a URL; vazio ou fora do contrato é recusado sem
 * requisição, com `.invalidOrderCode = true`. O erro do backend carrega `.status` (ausente em falha de rede: o
 * resultado é indeterminado) e `.apiMessage`, no mesmo padrão de sendReadyWhatsAppMessage.
 */
export async function revokeWhatsAppConsent(orderCode) {
    const code = normalizeOrderCode(orderCode);
    if (code === null) {
        const error = new Error('Código de pedido inválido');
        error.invalidOrderCode = true;
        throw error;
    }
    const response = await fetch(`${CONFIG.API_BASE_URL}/orders/${encodeURIComponent(code)}/whatsapp-opt-out`, {
        method: 'POST',
        headers: { ...authHeader() },
    });

    if (!response.ok) {
        const apiError = await response.json().catch(() => null);
        const apiMessage = typeof apiError?.message === 'string' ? apiError.message : null;
        const error = new Error(apiMessage || 'Erro ao registrar a recusa de WhatsApp');
        error.status = response.status;
        error.apiMessage = apiMessage;
        throw error;
    }
}
