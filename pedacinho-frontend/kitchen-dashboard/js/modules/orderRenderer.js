import { createElement, formatCurrency } from '../utils/domHelpers.js';

const ORDER_TYPE_LABELS = { DINE_IN: 'Local', TAKEAWAY: 'Viagem' };
const PAYMENT_LABELS = { CASH: 'Dinheiro', PIX: 'PIX', CREDIT_CARD: 'Crédito', DEBIT_CARD: 'Débito' };

/**
 * Selo de pagamento do ticket. Pedido ONLINE só chega à cozinha depois do PIX confirmado pelo backend: está pago.
 * Pedido de balcão (ou antigo, sem paymentMode) é cobrado no restaurante, na forma que o cliente escolheu: o sistema
 * não registra esse pagamento e o selo nunca diz "pago".
 */
export function paymentBadge(order) {
    const method = PAYMENT_LABELS[order.paymentMethod] ?? 'a combinar';
    return order.paymentMode === 'ONLINE'
        ? { text: `Pago online · ${method}`, kind: 'paid' }
        : { text: `Cobrar no balcão · ${method}`, kind: 'due' };
}

/** O backend devolve a retirada como HH:MM:SS; no ticket interessa só HH:MM. Valor fora do formato é mostrado como veio. */
export function formatPickupTime(value) {
    const match = /^(\d{2}:\d{2})(:\d{2})?$/.exec(String(value ?? ''));
    return match ? match[1] : String(value ?? '');
}

const NEXT_ACTION_LABEL = {
    RECEIVED: 'Iniciar preparo',
    PREPARING: 'Marcar como pronto',
    READY: 'Marcar como entregue',
};

const NEXT_STATUS = {
    RECEIVED: 'PREPARING',
    PREPARING: 'READY',
    READY: 'DELIVERED',
};

/**
 * O aviso por WhatsApp só faz sentido (e só é aceito pelo backend) com o pedido em READY, em viagem e com
 * telefone. Antes disso o botão nem aparece; o status exibido é sempre o persistido no backend.
 */
export function canNotifyReady(order) {
    return order.status === 'READY' && order.orderType === 'TAKEAWAY' && Boolean(order.phoneNumber);
}

const OPT_OUT_STATUSES = ['RECEIVED', 'PREPARING', 'READY', 'DELIVERED'];
export const OPT_OUT_LABEL = 'Não receber WhatsApp';
export const OPT_OUT_DONE_LABEL = 'Recusa registrada';

/**
 * Recusa de avisos por WhatsApp (opt-out) pela equipe: vale em qualquer status exibido no quadro, para pedidos com
 * telefone de 10 ou 11 dígitos (o mesmo intervalo que o backend aceita). O backend continua decidindo: um telefone
 * que ele não aceitar volta como 422.
 */
export function canRecordOptOut(order) {
    const digits = (order.phoneNumber || '').toString().replace(/\D/g, '');
    return OPT_OUT_STATUSES.includes(order.status) && (digits.length === 10 || digits.length === 11);
}

/**
 * Monta o ticket completo de um pedido. `onAdvance` é chamado com
 * (orderCode, nextStatus) quando o funcionário confirma o avanço — a decisão
 * de QUAL é o próximo status vive aqui (NEXT_STATUS), não espalhada pelos
 * botões de cada coluna.
 *
 * `onOptOut` (opcional) recebe o código quando o funcionário pede para registrar a recusa de avisos por WhatsApp;
 * sem ele o botão não é criado. `optedOut` indica que a recusa já foi registrada NESTA sessão (o ticket nasce com a
 * recusa e o aviso desabilitados); a API não informa isso depois de recarregar a página.
 */
export function createOrderTicket(order, onAdvance, onNotifyReady, onOptOut = null, { optedOut = false } = {}) {
    const ticket = createElement('article', {
        className: 'ticket',
        dataset: { orderCode: order.orderCode, status: order.status, timerState: order.timerState },
    });

    const showsTimer = order.status === 'RECEIVED' || order.status === 'PREPARING';

    ticket.append(
        createElement('header', { className: 'ticket__header' }, [
            createElement('span', { className: 'ticket__code' }, [order.orderCode]),
            showsTimer
                ? createElement('span', { className: 'ticket__timer', dataset: { role: 'timer-badge' } },
                    [timerLabel(order.timerState)])
                : createElement('span', {}, []),
        ]),

        createElement('h3', { className: 'ticket__customer' }, [order.customerName]),
        createElement('p', { className: 'ticket__meal' }, [order.mealName]),
        order.sideDishName
            ? createElement('p', { className: 'ticket__side-dish' }, [`+ ${order.sideDishName}`])
            : createElement('span', {}, []),

        order.extras && order.extras.length > 0
            ? createElement('p', { className: 'ticket__extras' },
                [`Extras: ${order.extras.map((e) => e.extraName).join(', ')}`])
            : createElement('span', {}, []),

        // Bebidas: mesmo padrão de snapshot já usado para extras
        // (order.drinks já vem populado na OrderResponse via
        // OrderMapper.toDrinkResponse — nenhuma mudança de backend
        // necessária aqui). Diferente de extras, essa seção sempre aparece,
        // mostrando "Nenhuma bebida" quando a lista vier vazia.
        createElement('div', { className: 'ticket__drinks' }, [
            createElement('p', { className: 'ticket__drinks-label' }, ['Bebidas:']),
            order.drinks && order.drinks.length > 0
                ? createElement('ul', { className: 'ticket__drinks-list' },
                    order.drinks.map((d) => createElement('li', {}, [d.drinkName])))
                : createElement('p', { className: 'ticket__drinks-empty' }, ['Nenhuma bebida']),
        ]),

        createElement('div', { className: 'ticket__meta' }, [
            createElement('span', { className: `ticket__badge ticket__badge--${order.orderType.toLowerCase()}` },
                [ORDER_TYPE_LABELS[order.orderType]]),
            createElement('span', { className: 'ticket__badge' }, [formatPickupTime(order.pickupTime)]),
            createElement('span', { className: `ticket__badge ticket__badge--${paymentBadge(order).kind}` },
                [paymentBadge(order).text]),
        ]),

        // Clicar no telefone dispara o envio automático da mensagem de
        // WhatsApp (POST /orders/{orderCode}/whatsapp-ready-message) — não
        // abre mais o WhatsApp Web em nova aba, por isso virou <button> em
        // vez de <a href="https://wa.me/...">. Só existe com o pedido READY
        // (ver canNotifyReady); o resultado do envio aparece na linha logo abaixo.
        canNotifyReady(order)
            ? createElement('button', {
                className: 'ticket__contact',
                type: 'button',
                dataset: { role: 'notify-button' },
                onClick: () => onNotifyReady(order.orderCode),
            }, [`📲 Avisar no WhatsApp · ${formatPhoneDisplay(order.phoneNumber)}`])
            : createElement('span', {}, []),

        canNotifyReady(order)
            ? createElement('p', {
                className: 'ticket__notify-status hidden',
                dataset: { role: 'notify-status' },
                role: 'status',
                'aria-live': 'polite',
            }, [])
            : createElement('span', {}, []),

        order.orderType === 'TAKEAWAY'
            ? createElement('p', { className: 'ticket__cutlery' },
                [`Talher descartável: ${order.needsDisposableCutlery ? 'Sim' : 'Não'}`])
            : createElement('span', {}, []),

        order.observation
            ? createElement('p', { className: 'ticket__observation' }, [`"${order.observation}"`])
            : createElement('span', {}, []),

        // Total do pedido (prato + acompanhamento + extras), não só o preço do
        // prato principal — é o valor que a cozinha/caixa precisa conferir.
        createElement('p', { className: 'ticket__price' }, [formatCurrency(order.totalPrice)]),
    );

    if (NEXT_ACTION_LABEL[order.status]) {
        ticket.append(
            createElement('button', {
                className: 'ticket__action',
                type: 'button',
                onClick: () => onAdvance(order.orderCode, NEXT_STATUS[order.status]),
            }, [NEXT_ACTION_LABEL[order.status]])
        );
    }

    // Seção separada, depois do botão de avançar: registrar a recusa não muda o status do pedido.
    if (onOptOut && canRecordOptOut(order)) {
        ticket.append(
            createElement('div', { className: 'ticket__optout' }, [
                createElement('button', {
                    className: 'ticket__optout-button',
                    type: 'button',
                    dataset: { role: 'optout-button' },
                    'aria-label': `${OPT_OUT_LABEL}: registrar a recusa de avisos do cliente do pedido ${order.orderCode}`,
                    onClick: () => onOptOut(order.orderCode),
                }, [OPT_OUT_LABEL]),
                createElement('p', {
                    className: 'ticket__optout-status hidden',
                    dataset: { role: 'optout-status' },
                    role: 'status',
                    'aria-live': 'polite',
                    tabindex: '-1',
                }, []),
            ])
        );
    }

    if (optedOut) markTicketOptedOut(ticket);
    return ticket;
}

/** Atualiza só o badge de timer de um ticket já renderizado — sem recriar o DOM inteiro. */
export function updateTicketTimerState(ticket, timerState) {
    ticket.dataset.timerState = timerState;
    const badge = ticket.querySelector('[data-role="timer-badge"]');
    if (badge) badge.textContent = timerLabel(timerState);
}

/** Desabilita o botão de WhatsApp enquanto a chamada está em andamento (evita cliques repetidos). */
export function setTicketNotifyBusy(ticket, busy) {
    const button = ticket.querySelector('[data-role="notify-button"]');
    if (!button) return;
    button.disabled = busy || isOptedOut(ticket);
    button.setAttribute('aria-busy', busy ? 'true' : 'false');
}

/** Desabilita o botão de recusa enquanto a chamada está em andamento; depois de registrada, ele fica desabilitado. */
export function setTicketOptOutBusy(ticket, busy) {
    const button = ticket.querySelector('[data-role="optout-button"]');
    if (!button) return;
    button.disabled = busy || isOptedOut(ticket);
    button.setAttribute('aria-busy', busy ? 'true' : 'false');
}

/** Mostra no ticket o resultado do registro da recusa: kind = 'ok' | 'info' | 'error'. Sempre como texto. */
export function showTicketOptOutNotice(ticket, { kind, text }) {
    const notice = ticket.querySelector('[data-role="optout-status"]');
    if (!notice) return;
    notice.className = `ticket__optout-status ticket__optout-status--${kind}`;
    notice.textContent = text;
}

/**
 * Recusa registrada nesta sessão: o botão de recusa vira "Recusa registrada" e o aviso por WhatsApp do ticket
 * deixa de estar disponível. Não muda o status do pedido.
 */
export function markTicketOptedOut(ticket) {
    ticket.dataset.whatsappOptedOut = 'true';
    const optOut = ticket.querySelector('[data-role="optout-button"]');
    if (optOut) {
        optOut.disabled = true;
        optOut.setAttribute('aria-disabled', 'true');
        optOut.setAttribute('aria-label',
            `${OPT_OUT_DONE_LABEL}: o cliente do pedido ${ticket.dataset.orderCode} não recebe avisos por WhatsApp`);
        optOut.textContent = OPT_OUT_DONE_LABEL;
    }
    const notify = ticket.querySelector('[data-role="notify-button"]');
    if (notify) {
        notify.disabled = true;
        notify.setAttribute('aria-disabled', 'true');
        notify.setAttribute('title', 'O cliente pediu para não receber avisos por WhatsApp');
    }
}

function isOptedOut(ticket) {
    return ticket.dataset.whatsappOptedOut === 'true';
}

/** Mostra, no próprio ticket, o resultado do aviso: kind = 'ok' | 'info' | 'error'. */
export function showTicketNotice(ticket, { kind, text }) {
    const notice = ticket.querySelector('[data-role="notify-status"]');
    if (!notice) return;
    notice.className = `ticket__notify-status ticket__notify-status--${kind}`;
    notice.textContent = text;
}

function timerLabel(timerState) {
    if (timerState === 'RED') return 'Atrasado';
    if (timerState === 'YELLOW') return 'Atenção';
    return 'No prazo';
}

function formatPhoneDisplay(phone) {
    const digitsOnly = (phone || '').toString().replace(/\D/g, '');

    if (digitsOnly.length === 11) {
        return `(${digitsOnly.slice(0, 2)}) ${digitsOnly.slice(2, 7)}-${digitsOnly.slice(7)}`;
    }

    if (digitsOnly.length === 10) {
        return `(${digitsOnly.slice(0, 2)}) ${digitsOnly.slice(2, 6)}-${digitsOnly.slice(6)}`;
    }

    return phone;
}