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

// K1 — o que a faixa #board-error mostra. O tempo real passa por: 'idle' (ainda não conectou), 'lost' (caiu ou a
// tentativa falhou), 'recovering' (reconectou, aguardando a ressincronização) e 'ok'. O aviso de conexão só sai
// em 'ok', isto é, depois de a reconexão E a consulta dos pedidos terem dado certo.
const CONNECTION_LOST_TEXT = 'Conexão com a cozinha interrompida. Tentando reconectar... '
    + 'Novos pedidos podem não aparecer até a conexão voltar.';
let realtime = 'idle';
let syncError = null; // texto da última falha ao carregar/atualizar os pedidos, ou null
let syncSeq = 0; // só a ressincronização mais recente pode mexer no quadro
let sessionEnded = false; // logout ou sessão vencida: nada da sessão antiga mexe mais na tela

// Ressincronização de segurança. O WebSocket é o caminho normal, mas um aviso pode se perder (falha do broker, conexão
// morta em silêncio): o pedido está gravado e ninguém na cozinha o vê. A cada minuto, com a conexão dada como boa, a
// tela consulta os pedidos ativos; o que faltava aparece e nada duplica (mesma rotina da reconexão).
const SAFETY_SYNC_INTERVAL_MS = 60_000;
let safetySyncTimer = null;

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

/** Encerra o tempo real desta sessão: sem reconexão, sem eventos e sem respostas atrasadas mexendo na tela. */
function stopRealtime() {
    sessionEnded = true;
    stopSafetySync();
    stompClient?.disconnect();
}

function startSafetySync() {
    stopSafetySync();
    safetySyncTimer = setInterval(() => {
        if (sessionEnded) return;
        if (!hasValidSession()) {
            // Com o token vencido o backend já não entrega pedidos a esta tela: volta ao login em vez de ficar muda.
            stopRealtime();
            expireSession();
            return;
        }
        if (realtime !== 'ok') return; // em queda ou reconectando: a reconexão já ressincroniza
        syncOrders();
    }, SAFETY_SYNC_INTERVAL_MS);
}

function stopSafetySync() {
    if (safetySyncTimer !== null) clearInterval(safetySyncTimer);
    safetySyncTimer = null;
}

function renderBoardNotice() {
    const banner = qs('#board-error');
    const text = (realtime === 'lost' || realtime === 'recovering') ? CONNECTION_LOST_TEXT : syncError;
    if (text) {
        banner.textContent = text;
        show(banner);
    } else {
        hide(banner);
    }
}

/** A conexão caiu, falhou ao abrir ou deu erro de transporte. O wsClient continua tentando sozinho. */
function handleConnectionLost() {
    if (sessionEnded) return;
    if (!hasValidSession()) {
        // Sem sessão válida não há o que reconectar: volta ao login em vez de insistir com o token vencido.
        stopRealtime();
        expireSession();
        return;
    }
    realtime = 'lost';
    renderBoardNotice();
}

function expireSession() {
    alert('Sua sessão expirou. Faça login novamente.');
    clearSession();
    window.location.reload();
}

function handleLogout() {
    stopRealtime();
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
    if (!sessionEnded) startSafetySync();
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
        expireSession();
        return true;
    }
    if (err.status === 403) {
        alert('Você não tem permissão para essa ação.');
        return true;
    }
    return false;
}

/** Texto da faixa quando a lista de pedidos não veio. Nunca repete o que o servidor ou o navegador disseram. */
function ordersFailureText(err, action) {
    const slow = err?.timeout === true ? 'O servidor demorou para responder. ' : '';
    return `${slow}Não foi possível ${action} os pedidos. Recarregue a página.`;
}

async function loadInitialOrders() {
    try {
        const orders = await fetchActiveOrders();
        if (sessionEnded) return;
        columnManager.init(orders);
    } catch (err) {
        if (sessionEnded || handleAuthError(err)) return;
        console.error('Falha ao carregar pedidos ativos:', err);
        syncError = ordersFailureText(err, 'carregar');
        renderBoardNotice();
    }
}

/**
 * Recarrega os pedidos ativos do backend e reconcilia o board (ver ColumnManager.sync). Usado quando o
 * WebSocket (re)conecta — eventos perdidos durante a queda não voltam sozinhos — e depois de um conflito
 * de status, que indica que a tela estava desatualizada.
 *
 * @returns {Promise<boolean|undefined>} true se o quadro reflete o backend; false se a consulta falhou;
 * undefined se a resposta foi descartada (sessão encerrada, consulta mais nova em andamento ou 401/403).
 */
async function syncOrders() {
    const seq = ++syncSeq;
    const token = columnManager.beginSync();
    // Resposta de uma sessão encerrada, ou ultrapassada por uma ressincronização mais nova, é descartada: uma
    // lista antiga não pode trazer de volta um pedido que a mais recente já tirou do quadro.
    const superseded = () => sessionEnded || seq !== syncSeq;
    try {
        const orders = await fetchActiveOrders();
        if (superseded()) return undefined;
        columnManager.sync(orders, token);
        syncError = null;
    } catch (err) {
        if (superseded() || handleAuthError(err)) return undefined;
        console.error('Falha ao sincronizar pedidos:', err);
        syncError = ordersFailureText(err, 'atualizar');
    }
    // A reconexão só conta como concluída aqui. Uma ressincronização feita durante a queda (ex.: após um 409)
    // não tira o aviso de conexão, porque o estado continua 'lost'.
    if (realtime === 'recovering') realtime = 'ok';
    renderBoardNotice();
    return syncError === null;
}

/**
 * Leitura do quadro a cada conexão pronta, em duas passagens.
 *
 * O SUBSCRIBE segue pelo WebSocket e a leitura por HTTP: o backend pode responder a leitura antes de registrar a
 * assinatura. Um pedido liberado nesse intervalo não está na lista lida e também não chega como evento. A segunda
 * leitura só parte depois da resposta da primeira, quando a assinatura enviada antes dela já está ativa: o que
 * escapou entra no quadro em seguida, em vez de esperar o ciclo de segurança. Se a primeira falha, não há segunda.
 */
async function syncAfterSubscribe() {
    const loaded = await syncOrders();
    if (loaded && !sessionEnded && realtime === 'ok') await syncOrders();
}

async function handleAdvance(orderCode, nextStatus) {
    if (advancing.has(orderCode)) return;
    advancing.add(orderCode);
    try {
        // A resposta da API já traz o pedido persistido: o ticket é movido a partir dela, sem depender
        // de o evento do WebSocket chegar. O evento ORDER_STATUS_CHANGED que o backend publica em
        // seguida (para as outras telas conectadas) é idempotente no ColumnManager e não duplica nada.
        const updated = await updateOrderStatus(orderCode, nextStatus);
        if (sessionEnded) return;
        columnManager.applyServerOrder(updated);
    } catch (err) {
        if (sessionEnded || handleAuthError(err)) return;
        if (err.status === undefined || err.status >= 500) {
            // Tempo esgotado, falha de rede ou erro 5xx: o backend pode ou não ter aplicado a mudança (um 500
            // pode vir depois de o pedido já estar gravado). Nada é repetido sozinho; a tela consulta o backend
            // uma vez e mostra o que estiver persistido.
            alert('Não foi possível confirmar se o pedido foi atualizado. A tela vai mostrar a situação atual; '
                + 'confira o pedido antes de avançar de novo.');
            if (await syncOrders() === false) {
                syncError = 'Não foi possível confirmar a situação dos pedidos. Recarregue a página antes de avançar qualquer pedido.';
                renderBoardNotice();
            }
            return;
        }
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
            if (sessionEnded) return;
            // O cliente STOMP já reassina os tópicos existentes a cada reconexão; assinar de novo aqui
            // duplicaria os eventos. Assina só na primeira vez.
            if (!kitchenTopicSubscribed) {
                stompClient.subscribe('/topic/kitchen-orders', handleKitchenEvent);
                kitchenTopicSubscribed = true;
            }
            // A cada conexão pronta (inclusive a primeira e as reconexões), o estado volta do backend. Depois
            // de uma queda, o aviso continua até essa consulta terminar.
            realtime = realtime === 'lost' ? 'recovering' : 'ok';
            syncAfterSubscribe();
        },
        (err) => {
            console.error('Falha na conexão WebSocket:', err);
            handleConnectionLost();
        },
        authHeader,
        handleConnectionLost,
    );
}

function handleKitchenEvent(message) {
    if (sessionEnded) return;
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