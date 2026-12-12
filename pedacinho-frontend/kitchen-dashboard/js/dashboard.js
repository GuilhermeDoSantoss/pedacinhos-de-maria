import { CONFIG } from './config.js';
import { qs, show, hide } from './utils/domHelpers.js';
import { fetchActiveOrders, updateOrderStatus, sendReadyWhatsAppMessage, revokeWhatsAppConsent } from './api/ordersApi.js';
import { ColumnManager } from './modules/columnManager.js';
import { StompClient } from './modules/wsClient.js';
import { hasValidSession, clearSession, authHeader } from './auth/session.js';
import { initAuthGate } from './auth/authGate.js';
import { createReadyNotifier, resendConfirmationText } from './modules/whatsappNotifier.js';
import { createOptOutRecorder, optOutConfirmationText, normalizeOrderCode } from './modules/whatsappOptOut.js';

let columnManager;
let stompClient;
let notifyReady;
let recordOptOut;
let optOutFormCode; // undefined: nenhum envio do formulário em andamento; null: código inválido; senão, o código
let kitchenTopicSubscribed = false;
const advancing = new Set(); // pedidos com PATCH de status em andamento (evita clique duplo)

/**
 * NOVO (Fase 2B): ponto de entrada agora decide entre a tela de auth e a
 * área da cozinha, em vez de ir direto pro gate de início de turno. O board
 * em si (colunas, WebSocket, ações de pedido) continua exatamente como
 * era — só ganhou uma guarda na frente.
 */
function bootstrapApp() {
    if (hasValidSession()) {
        enterKitchenArea();
    } else {
        showAuthGate();
    }
}

function showAuthGate() {
    show(qs('#auth-gate'));
    hide(qs('#shift-gate'));
    hide(qs('#board'));
    initAuthGate(enterKitchenArea);
}

/** Chamado tanto na carga inicial (sessão já válida) quanto após login bem-sucedido. */
function enterKitchenArea() {
    hide(qs('#auth-gate'));
    show(qs('#shift-gate'));
    qs('#start-shift-button').addEventListener('click', startShift, { once: true });
    qs('#logout-button')?.addEventListener('click', handleLogout);
}

function handleLogout() {
    clearSession();
    // Recarregar é a forma mais simples de resetar todo o estado em memória
    // (columnManager, conexão STOMP) sem introduzir um mecanismo de reset
    // manual só para esse caso raro — condizente com "não introduzir
    // complexidade desnecessária" já pedido para o resto do projeto.
    window.location.reload();
}

async function startShift() {
    hide(qs('#shift-gate'));
    show(qs('#board'));

    columnManager = new ColumnManager(handleAdvance, handleNotifyReady, handleOptOut);
    notifyReady = createReadyNotifier({
        send: sendReadyWhatsAppMessage,
        askResendConfirmation: (orderCode) => window.confirm(resendConfirmationText(orderCode)),
        showResult: (orderCode, result) => columnManager.showNotifyResult(orderCode, result),
        setBusy: (orderCode, busy) => columnManager.setNotifyBusy(orderCode, busy),
        handleAuthError,
    });
    // Um único fluxo de recusa (confirmação, um clique por vez, mensagens) para os tickets e para o formulário.
    recordOptOut = createOptOutRecorder({
        revoke: revokeWhatsAppConsent,
        askConfirmation: (orderCode) => window.confirm(optOutConfirmationText(orderCode)),
        showResult: showOptOutResult,
        setBusy: setOptOutBusy,
        handleAuthError,
    });
    qs('#optout-form')?.addEventListener('submit', handleOptOutFormSubmit);

    await loadInitialOrders();
    connectWebSocket();
}

/**
 * Fase 3: /api/v1/kitchen/** também passou a exigir JWT — mesmo tratamento
 * de 401/403 que já existia só para whatsapp-ready-message (Fase 2B),
 * agora extraído pra um único lugar em vez de duplicado nos 3 pontos de
 * chamada.
 *
 * @returns {boolean} true se o erro era 401/403 e já foi tratado (quem
 * chamou não precisa fazer mais nada); false se é outro tipo de erro.
 */
function handleAuthError(err) {
    if (err.status === 401) {
        alert('Sua sessão expirou. Faça login novamente.');
        clearSession();
        window.location.reload();
        return true;
    }
    if (err.status === 403) {
        alert('Você não tem permissão para essa ação.');
        return true;
    }
    return false;
}

async function loadInitialOrders() {
    try {
        const orders = await fetchActiveOrders();
        columnManager.init(orders);
    } catch (err) {
        if (handleAuthError(err)) return;
        console.error('Falha ao carregar pedidos ativos:', err);
        qs('#board-error').textContent = 'Não foi possível carregar os pedidos. Recarregue a página.';
        show(qs('#board-error'));
    }
}

/**
 * Recarrega os pedidos ativos do backend e reconcilia o board (ver ColumnManager.sync). Usado quando o
 * WebSocket (re)conecta — eventos perdidos durante a queda não voltam sozinhos — e depois de um conflito
 * de status, que indica que a tela estava desatualizada.
 */
async function syncOrders() {
    const token = columnManager.beginSync();
    try {
        const orders = await fetchActiveOrders();
        columnManager.sync(orders, token);
        hide(qs('#board-error'));
    } catch (err) {
        if (handleAuthError(err)) return;
        console.error('Falha ao sincronizar pedidos:', err);
        qs('#board-error').textContent = 'Não foi possível atualizar os pedidos. Recarregue a página.';
        show(qs('#board-error'));
    }
}

async function handleAdvance(orderCode, nextStatus) {
    if (advancing.has(orderCode)) return;
    advancing.add(orderCode);
    try {
        // A resposta da API já traz o pedido persistido: o ticket é movido a partir dela, sem depender
        // de o evento do WebSocket chegar. O evento ORDER_STATUS_CHANGED que o backend publica em
        // seguida (para as outras telas conectadas) é idempotente no ColumnManager e não duplica nada.
        const updated = await updateOrderStatus(orderCode, nextStatus);
        columnManager.applyServerOrder(updated);
    } catch (err) {
        if (handleAuthError(err)) return;
        if (err.status === 404 || err.status === 409) {
            // O pedido mudou em outra tela ou deixou de existir: esta tela estava desatualizada.
            alert('Este pedido foi alterado em outro lugar. A tela será atualizada.');
            await syncOrders();
            return;
        }
        console.error('Falha ao atualizar status:', err);
        alert('Não foi possível atualizar o pedido. Tente novamente.');
    } finally {
        advancing.delete(orderCode);
    }
}

/**
 * Chamado quando o funcionário clica no telefone do cliente no ticket (só existe com o pedido READY).
 * Toda a lógica — confirmação explícita de reenvio, mensagens de erro, um clique por vez — vive em
 * whatsappNotifier.js. Protegido por JWT desde a Fase 2A.
 */
function handleNotifyReady(orderCode) {
    return notifyReady(orderCode);
}

/**
 * Recusa de avisos por WhatsApp (opt-out) a partir do botão do ticket. Toda a regra — confirmação explícita,
 * um clique por vez, mensagens e resultado incerto — vive em whatsappOptOut.js; aqui só se liga à tela.
 */
function handleOptOut(orderCode) {
    return recordOptOut(orderCode);
}

/**
 * Formulário "Registrar recusa por código do pedido", para pedidos que não estão no quadro (entregues em outro
 * turno, cancelados). Usa o mesmo fluxo do ticket; o código é normalizado e validado antes de qualquer requisição.
 */
async function handleOptOutFormSubmit(event) {
    event.preventDefault();
    if (optOutFormCode !== undefined) return; // um envio do formulário por vez
    const input = qs('#optout-code');
    optOutFormCode = normalizeOrderCode(input.value);
    try {
        const result = await recordOptOut(input.value);
        if (result?.recorded === true) input.value = '';
    } finally {
        optOutFormCode = undefined;
    }
}

function isFromOptOutForm(orderCode) {
    return optOutFormCode !== undefined && orderCode === optOutFormCode;
}

function showOptOutResult(orderCode, result) {
    columnManager.showOptOutResult(orderCode, result);
    if (!isFromOptOutForm(orderCode)) return;
    const status = qs('#optout-form-status');
    if (!status) return;
    status.className = `optout-form__status optout-form__status--${result.kind}`;
    status.textContent = result.text; // sempre como texto, inclusive a mensagem da API
}

function setOptOutBusy(orderCode, busy) {
    columnManager.setOptOutBusy(orderCode, busy);
    if (!isFromOptOutForm(orderCode)) return;
    const submit = qs('#optout-submit');
    if (!submit) return;
    submit.disabled = busy;
    submit.setAttribute('aria-busy', busy ? 'true' : 'false');
}

function connectWebSocket() {
    stompClient = new StompClient(CONFIG.WS_URL);

    stompClient.connect(
        () => {
            // O cliente STOMP já reassina os tópicos existentes a cada reconexão; assinar de novo aqui
            // duplicaria os eventos. Assina só na primeira vez.
            if (!kitchenTopicSubscribed) {
                stompClient.subscribe('/topic/kitchen-orders', handleKitchenEvent);
                kitchenTopicSubscribed = true;
            }
            // A cada conexão pronta (inclusive a primeira e as reconexões), o estado volta do backend.
            syncOrders();
        },
        (err) => console.error('Falha na conexão WebSocket:', err),
        authHeader,
    );
}

function handleKitchenEvent(message) {
    if (message.order) {
        columnManager.addOrder(message.order);
        return;
    }

    if (message.newStatus) {
        columnManager.moveOrder(message.orderCode, message.newStatus);
        return;
    }

    if (message.timerState) {
        // Só atualiza o selo de cor (verde/amarelo/vermelho). O cronômetro nunca muda o status do pedido:
        // quem decide que o pedido está pronto é a cozinha, pelo botão, e só o que o backend persistiu aparece.
        columnManager.updateTimerState(message.orderCode, message.timerState);
    }
}

document.addEventListener('DOMContentLoaded', bootstrapApp);