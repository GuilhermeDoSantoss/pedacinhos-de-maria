import { qs } from '../utils/domHelpers.js';
import {
    createOrderTicket, updateTicketTimerState, setTicketNotifyBusy, showTicketNotice, setTicketOptOutBusy,
    showTicketOptOutNotice, markTicketOptedOut,
} from './orderRenderer.js';

const COLUMN_BY_STATUS = {
    RECEIVED: 'column-waiting',
    PREPARING: 'column-preparing',
    READY: 'column-ready',
    DELIVERED: 'column-delivered',
};

/**
 * Ordem do fluxo no backend (OrderStatus.allowedNextStates): o backend nunca volta um pedido, então um
 * evento com status igual ou anterior ao exibido é repetido ou atrasado e deve ser ignorado.
 * CANCELLED não tem coluna: o ticket sai do board.
 */
const STATUS_RANK = { PENDING_PAYMENT: 0, RECEIVED: 1, PREPARING: 2, READY: 3, DELIVERED: 4 };

/**
 * Espelho visual do estado PERSISTIDO no backend. Nenhum pedido muda de coluna por conta própria: só por
 * resposta da API, evento do WebSocket ou ressincronização com GET /kitchen/orders. Mantém um Map de orderCode →
 * {order, element} para poder mover/atualizar um ticket específico sem
 * precisar re-renderizar as 4 colunas inteiras a cada evento — importante
 * porque em um turno movimentado o board recebe eventos com frequência, e
 * recriar todo o DOM a cada um deles causaria flicker perceptível.
 */
export class ColumnManager {
    #orders = new Map(); // orderCode -> { order, element, touched }
    #clock = 0; // contador de alterações locais: permite à ressincronização não apagar o que chegou depois do GET
    #onAdvance;
    #onNotifyReady;
    #onOptOut;
    // Pedidos cuja recusa de WhatsApp foi registrada NESTA sessão (só códigos, só em memória): o ticket recriado por
    // evento, resposta da API ou ressincronização continua com a recusa e o aviso desabilitados.
    #optedOut = new Set();

    constructor(onAdvance, onNotifyReady, onOptOut = null) {
        this.#onAdvance = onAdvance;
        this.#onNotifyReady = onNotifyReady;
        this.#onOptOut = onOptOut;
    }

    /** Carga inicial (GET /kitchen/orders) — substitui tudo que existir nas colunas. */
    init(orders) {
        for (const column of Object.values(COLUMN_BY_STATUS)) {
            qs(`#${column} .column__list`).innerHTML = '';
        }
        this.#orders.clear();

        for (const order of orders) {
            this.#renderNew(order);
        }
    }

    /** Novo pedido chegou via ORDER_CREATED — sempre entra na coluna "Aguardando". */
    addOrder(order) {
        if (this.#orders.has(order.orderCode)) return; // evita duplicar se o evento chegar 2x
        this.#renderNew(order);
    }

    /**
     * Pedido mudou de status (resposta da API, evento do WebSocket de qualquer dashboard conectado ou
     * ressincronização) — move o ticket de coluna. É idempotente: o mesmo evento chegando pela API e pelo
     * WebSocket move o ticket uma única vez.
     *
     * @param orderData dados completos do pedido, quando a origem os tem (resposta da API)
     * @returns {boolean} true se o board mudou
     */
    moveOrder(orderCode, newStatus, orderData = null) {
        const entry = this.#orders.get(orderCode);
        if (!entry) return false; // pedido não está carregado neste board (ex.: já tinha sido entregue antes do load)

        if (newStatus === 'CANCELLED') {
            entry.element.remove();
            this.#orders.delete(orderCode);
            return true;
        }

        const newRank = STATUS_RANK[newStatus];
        if (newRank === undefined || !COLUMN_BY_STATUS[newStatus] || newRank <= STATUS_RANK[entry.order.status]) {
            return false; // desconhecido, repetido ou atrasado
        }

        // Timer deixa de ser rastreado a partir de READY (o backend também para de
        // varrer esse pedido no scheduler) — zera aqui para não contar como
        // "vermelho pendente" em hasAnyRedTicket() depois que a cozinha já resolveu.
        const timerState = (newStatus === 'READY' || newStatus === 'DELIVERED')
            ? null
            : (orderData?.timerState ?? entry.order.timerState);

        entry.order = { ...entry.order, ...(orderData ?? {}), status: newStatus, timerState };
        entry.element.remove();

        const newElement = this.#createTicket(entry.order);
        qs(`#${COLUMN_BY_STATUS[newStatus]} .column__list`).prepend(newElement);
        entry.element = newElement;
        entry.touched = ++this.#clock;
        return true;
    }

    /** Aplica um pedido vindo do backend (resposta do PATCH ou GET): cria o ticket se faltar, ou avança o existente. */
    applyServerOrder(order) {
        if (!this.#orders.has(order.orderCode)) {
            return this.#renderNew(order);
        }
        return this.moveOrder(order.orderCode, order.status, order);
    }

    /** Marca o início de uma ressincronização: chamar ANTES de buscar a lista no backend. */
    beginSync() {
        return this.#clock;
    }

    /**
     * Reconcilia o board com a lista de pedidos ativos do backend (carga após reconexão do WebSocket ou após
     * conflito). Cria o que faltar, avança o que estiver atrasado e remove tickets que saíram da lista ativa
     * (entregues ou cancelados enquanto esta tela estava desconectada) — o mesmo resultado de recarregar a
     * página. Preserva tickets "Entregue" locais e tudo o que mudou DEPOIS de beginSync().
     */
    sync(orders, token = this.#clock) {
        const listed = new Set();
        for (const order of orders) {
            listed.add(order.orderCode);
            this.applyServerOrder(order);
        }
        for (const [orderCode, entry] of [...this.#orders.entries()]) {
            if (listed.has(orderCode) || entry.order.status === 'DELIVERED' || entry.touched > token) continue;
            entry.element.remove();
            this.#orders.delete(orderCode);
        }
    }

    /** Desabilita/habilita o botão de WhatsApp do ticket enquanto a chamada está em andamento. */
    setNotifyBusy(orderCode, busy) {
        const entry = this.#orders.get(orderCode);
        if (entry) setTicketNotifyBusy(entry.element, busy);
    }

    /** Mostra no ticket o resultado do aviso de WhatsApp. */
    showNotifyResult(orderCode, result) {
        const entry = this.#orders.get(orderCode);
        if (entry) showTicketNotice(entry.element, result);
    }

    /** Desabilita/habilita o botão de recusa de WhatsApp do ticket enquanto a chamada está em andamento. */
    setOptOutBusy(orderCode, busy) {
        const entry = this.#orders.get(orderCode);
        if (entry) setTicketOptOutBusy(entry.element, busy);
    }

    /**
     * Mostra no ticket o resultado do registro da recusa (se o pedido estiver no quadro). Com recorded === true a
     * recusa fica marcada para o resto da sessão, inclusive se o ticket for recriado depois.
     */
    showOptOutResult(orderCode, result) {
        if (orderCode && result?.recorded === true) this.#optedOut.add(orderCode);
        const entry = orderCode ? this.#orders.get(orderCode) : null;
        if (!entry) return;
        showTicketOptOutNotice(entry.element, result);
        if (result?.recorded === true) {
            markTicketOptedOut(entry.element);
            entry.element.querySelector('[data-role="optout-status"]')?.focus?.();
        }
    }

    /** @returns {boolean} true se o novo estado é RED e o anterior não era — sinal para o main.js disparar o alerta sonoro. */
    updateTimerState(orderCode, timerState) {
        const entry = this.#orders.get(orderCode);
        if (!entry) return false;

        const wasRed = entry.order.timerState === 'RED';
        entry.order.timerState = timerState;
        updateTicketTimerState(entry.element, timerState);

        return timerState === 'RED' && !wasRed;
    }

    /** @returns {boolean} true se existe pelo menos um ticket em vermelho no board (o alerta continua tocando enquanto isso for true). */
    hasAnyRedTicket() {
        return Array.from(this.#orders.values()).some((entry) => entry.order.timerState === 'RED');
    }

    #renderNew(order) {
        if (!COLUMN_BY_STATUS[order.status]) return false; // PENDING_PAYMENT/CANCELLED não aparecem no board

        const element = this.#createTicket(order);
        qs(`#${COLUMN_BY_STATUS[order.status]} .column__list`).appendChild(element);

        this.#orders.set(order.orderCode, { order, element, touched: ++this.#clock });
        return true;
    }

    #createTicket(order) {
        return createOrderTicket(order, this.#onAdvance, this.#onNotifyReady, this.#onOptOut,
            { optedOut: this.#optedOut.has(order.orderCode) });
    }
}
