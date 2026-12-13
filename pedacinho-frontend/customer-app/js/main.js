import { CONFIG } from './config.js';
import { qs, show, hide } from './utils/domHelpers.js';
import { fetchMenu } from './api/menuApi.js';
import { withRetry } from './utils/retry.js';
import { renderMenu } from './modules/menuRenderer.js';
import { initOrderForm, selectMeal, resumePendingCheckout } from './modules/orderForm.js';
import { updateStatusBadge } from './modules/confirmationView.js';
import { StompClient } from './modules/wsClient.js';

/**
 * Esperas entre as tentativas de carregar o cardápio: 4 tentativas no total (até ~20 s cada, ver CATALOG_TIMEOUT_MS),
 * cobrindo o tempo que o backend leva para acordar no Render. Depois disso, mensagem e botão "Tentar novamente".
 */
export const MENU_RETRY_DELAYS_MS = [3_000, 8_000, 15_000];
const WAKING_UP_TEXT = 'O sistema está iniciando. Isso pode levar até 1 minuto, aguarde...';
const LOADING_TEXT = 'Carregando cardápio...';

let menuLoadInFlight = null;

async function bootstrap() {
    initOrderForm();
    qs('#menu-retry')?.addEventListener('click', () => loadMenu());
    await loadMenu();

    // A conexão WebSocket só assina o status do pedido DEPOIS que o pedido
    // existe (ver o listener de 'order-created' abaixo) — não há orderCode
    // para assinar antes disso, e abrir uma conexão STOMP sem nenhum uso
    // imediato desperdiçaria um handshake sem necessidade.
    window.addEventListener('order-created', (event) => {
        subscribeToOrderStatus(event.detail.orderCode);
    });

    // Depois do listener acima: um pedido recuperado também dispara 'order-created' e precisa ser assinado.
    await resumePendingCheckout();
}

/** Carrega o cardápio uma vez por vez: cliques repetidos em "Tentar novamente" não disparam cargas paralelas. */
function loadMenu() {
    menuLoadInFlight ??= loadMenuOnce().finally(() => { menuLoadInFlight = null; });
    return menuLoadInFlight;
}

async function loadMenuOnce() {
    const menuContainer = qs('#menu-list');
    const loadingState = qs('#menu-loading');
    const errorState = qs('#menu-error');
    const retryButton = qs('#menu-retry');

    hide(errorState);
    loadingState.textContent = LOADING_TEXT;
    show(loadingState);
    if (retryButton) retryButton.disabled = true;
    try {
        const menu = await withRetry(() => fetchMenu(), {
            delaysMs: MENU_RETRY_DELAYS_MS,
            onRetry: () => { loadingState.textContent = WAKING_UP_TEXT; },
        });
        hide(loadingState);
        show(menuContainer);
        renderMenu(menuContainer, menu, selectMeal);
    } catch (err) {
        console.error('Falha ao carregar cardápio:', err);
        hide(loadingState);
        show(errorState);
    } finally {
        if (retryButton) retryButton.disabled = false;
    }
}

function subscribeToOrderStatus(orderCode) {
    const client = new StompClient(CONFIG.WS_URL);

    client.connect(() => {
        client.subscribe(`/topic/order-status/${orderCode}`, (event) => {
            updateStatusBadge(event.newStatus);
        });
    }, (err) => {
        // Falha de conexão não impede o cliente de acompanhar o pedido — ele
        // ainda vê o status inicial (RECEIVED) renderizado na tela de
        // confirmação; só não recebe atualizações ao vivo até reconectar.
        console.warn('WebSocket indisponível no momento, tentando reconectar automaticamente', err);
    });
}

document.addEventListener('DOMContentLoaded', bootstrap);

