import { createElement, formatCurrency } from '../utils/domHelpers.js';
import { createPayment, fetchPayment, ApiRequestError, RequestTimeoutError } from '../api/orderApi.js';
import { savePendingCheckout } from '../utils/pendingCheckout.js';

const POLL_INTERVAL_MS = 4_000;
const FAILED_STATUSES = new Set(['EXPIRED', 'FAILED', 'CANCELLED']);
const UNAVAILABLE_MESSAGE = 'O PIX deste pedido não está disponível agora. Procure o atendimento do restaurante.';
const UNCONFIRMED_MESSAGE = 'Não conseguimos confirmar a geração do PIX. Consulte novamente para verificar seu pagamento.';

let pollTimer = null;
let countdownTimer = null;
// Muda a cada troca de tela: a resposta de uma consulta iniciada antes da troca é descartada.
let screen = 0;
// Saída do PIX para fazer outro pedido: quem monta a tela decide se ela existe; sem `leave`, não é oferecida.
let exit = { leave: null, order: null, onPaid: null };

/**
 * Tela de pagamento PIX do pedido online: mostra o PIX Copia e Cola na própria página, a contagem do prazo e
 * espera a confirmação do backend. Nunca leva o cliente a outro site, mesmo que a resposta traga um endereço de
 * checkout. Só o backend decide que o pagamento foi feito: copiar o código ou o cronômetro zerar não confirmam
 * nem encerram nada. `onPaid` roda quando o backend informa o pagamento confirmado.
 */
export function startPixPayment(container, order, onPaid, onLeave) {
    exit = { leave: onLeave ?? null, order, onPaid };
    // Lembra o pedido antes de pedir a cobrança: se a página for recarregada, o cliente o reencontra.
    savePendingCheckout(order.orderCode);
    requestCharge(container, order, onPaid);
}

/** Página recarregada ou reaberta: só CONSULTA a cobrança existente, nunca cria outra sozinho. */
export function resumePixPayment(container, order, onPaid, onLeave) {
    exit = { leave: onLeave ?? null, order, onPaid };
    return resume(container, order, onPaid);
}

async function resume(container, order, onPaid) {
    const current = newScreen();
    renderMessage(container, 'Consultando o seu pagamento...');
    try {
        const payment = await fetchPayment(order.orderCode);
        if (current === screen) handlePayment(container, order, payment, onPaid);
    } catch (err) {
        if (current !== screen) return;
        if (err instanceof ApiRequestError && err.status === 404) {
            renderRetry(container, 'O PIX deste pedido ainda não foi gerado.', 'Gerar PIX',
                () => requestCharge(container, order, onPaid));
            return;
        }
        console.warn('Falha ao consultar o pagamento');
        renderRetry(container, 'Não conseguimos consultar o seu pagamento agora.', 'Tentar de novo',
            () => resume(container, order, onPaid));
    }
}

/**
 * O código só é mostrado se tiver o formato básico de um PIX Copia e Cola (BR Code): texto simples, começando
 * por 000201, sem quebras de linha nem caracteres de controle. É o mesmo critério do backend.
 */
export function isUsablePixCode(value) {
    return typeof value === 'string' && value.length >= 40 && value.length <= 1024
        && value.startsWith('000201') && /^[\x20-\x7E]+$/.test(value);
}

async function requestCharge(container, order, onPaid) {
    const current = newScreen();
    renderMessage(container, 'Estamos preparando seu PIX. Isso pode levar alguns instantes.');
    try {
        // O backend devolve a cobrança que já existe para o pedido; repetir o pedido não duplica a cobrança.
        const payment = await createPayment(order.orderCode);
        if (current === screen) handlePayment(container, order, payment, onPaid);
    } catch (err) {
        if (current !== screen) return;
        if (err instanceof RequestTimeoutError) {
            recoverAfterTimeout(container, order, onPaid);
            return;
        }
        console.error('Falha ao gerar o pagamento');
        renderRetry(container, chargeErrorMessage(err), 'Tentar de novo', () => requestCharge(container, order, onPaid));
    }
}

/**
 * A criação não respondeu a tempo. Isso não prova que a cobrança não existe, então nada é criado de novo: faz
 * UMA consulta. Se a cobrança já existe, segue o fluxo normal. Se a consulta não a encontra (a criação pode
 * ainda estar em andamento no servidor) ou também falha, o resultado continua desconhecido e o cliente só pode
 * consultar de novo. Um novo PIX só é oferecido depois, por clique, quando outra consulta disser que não há.
 */
async function recoverAfterTimeout(container, order, onPaid) {
    const current = newScreen();
    renderMessage(container, 'Verificando o seu pagamento...');
    try {
        const payment = await fetchPayment(order.orderCode);
        if (current === screen) handlePayment(container, order, payment, onPaid);
    } catch {
        if (current !== screen) return;
        console.warn('Geração do PIX sem confirmação');
        renderRetry(container, UNCONFIRMED_MESSAGE, 'Consultar novamente', () => resume(container, order, onPaid));
    }
}

function chargeErrorMessage(err) {
    if (err instanceof ApiRequestError && err.apiError?.message) {
        return err.apiError.message;
    }
    return 'Não conseguimos gerar o PIX agora.';
}

function handlePayment(container, order, payment, onPaid) {
    newScreen();
    if (payment?.status === 'PAID') {
        onPaid();
    } else if (FAILED_STATUSES.has(payment?.status)) {
        renderExpired(container, order, onPaid);
    } else if (payment?.status === 'PENDING' && isUsablePixCode(payment.copyPaste)) {
        const current = screen;
        renderCharge(container, order, payment, onPaid);
        schedulePoll(container, order, onPaid, current);
    } else if (payment?.status === 'CREATED') {
        // A reserva existe, mas a cobrança ainda não ficou pronta no backend: nada a pagar e nada a criar aqui.
        renderRetry(container, 'Ainda estamos preparando o seu PIX. Consulte novamente em instantes.',
            'Consultar de novo', () => resume(container, order, onPaid));
    } else {
        // Sem um código válido não há o que pagar aqui: nenhum código vazio e nenhuma alternativa externa.
        renderRetry(container, UNAVAILABLE_MESSAGE, 'Consultar de novo', () => resume(container, order, onPaid));
    }
}

/**
 * Espera pela confirmação com UMA consulta por vez: a próxima só é marcada depois de a anterior terminar
 * (resposta, falha ou tempo esgotado), sempre com o mesmo intervalo, e só enquanto esta tela for a atual.
 */
function schedulePoll(container, order, onPaid, current) {
    pollTimer = setTimeout(async () => {
        await poll(container, order, onPaid, current);
        if (current === screen) schedulePoll(container, order, onPaid, current);
    }, POLL_INTERVAL_MS);
}

async function poll(container, order, onPaid, current) {
    try {
        const payment = await fetchPayment(order.orderCode);
        if (current === screen && (payment.status === 'PAID' || FAILED_STATUSES.has(payment.status))) {
            handlePayment(container, order, payment, onPaid);
        }
    } catch {
        console.warn('Falha ao consultar o pagamento, tentando de novo em instantes');
    }
}

function renderCharge(container, order, payment, onPaid) {
    const feedback = createElement('p', { className: 'pix__status', role: 'status' }, []);
    const copyButton = createElement('button', {
        className: 'btn btn--primary pix__copy',
        type: 'button',
        onClick: () => copyCode(payment.copyPaste, feedback),
    }, ['Copiar código PIX']);
    const countdown = createElement('p', { className: 'pix__countdown' }, []);
    const status = createElement('p', { className: 'pix__status' }, ['Aguardando o pagamento...']);
    status.setAttribute('aria-live', 'polite');

    container.innerHTML = '';
    container.append(
        createElement('h2', { className: 'step__title' }, ['Pague com PIX']),
        createElement('p', { className: 'step__subtitle' }, [`Pedido ${order.orderCode} · ${formatCurrency(payment.amount)}`]),
        createElement('ol', { className: 'pix__steps' }, [
            createElement('li', {}, ['Toque em “Copiar código PIX”.']),
            createElement('li', {}, ['Abra o app do seu banco e escolha PIX → “Pix Copia e Cola”.']),
            createElement('li', {}, ['Cole o código e confirme o pagamento.']),
        ]),
        createElement('p', { className: 'pix__code', 'aria-label': 'Código PIX Copia e Cola' }, [payment.copyPaste]),
        copyButton,
        feedback,
        countdown,
        status,
        createElement('p', { className: 'step__subtitle' }, ['Quando o pagamento for confirmado, seu pedido segue para a cozinha.']),
        ...leaveOption(container),
    );
    startCountdown(countdown, payment, () => renderExpired(container, order, onPaid));
}

function startCountdown(element, payment, onExpired) {
    // Prazo real de expiração do backend. O teto (agora + validade) evita mostrar tempo absurdo quando o
    // relógio do aparelho está atrasado; o polling corrige qualquer diferença, pois o backend decide.
    const validityMs = Date.parse(payment.expiresAt) - Date.parse(payment.createdAt);
    const deadline = Math.min(Date.parse(payment.expiresAt), Date.now() + validityMs);
    // Sem um prazo legível não se mostra prazo nenhum; a consulta ao backend continua decidindo.
    if (!Number.isFinite(deadline)) return;
    const update = () => {
        const remainingSeconds = Math.max(0, Math.ceil((deadline - Date.now()) / 1000));
        element.textContent = `Você tem ${formatClock(remainingSeconds)} para pagar`;
        if (remainingSeconds === 0) {
            onExpired();
        }
    };
    update();
    countdownTimer = setInterval(update, 1_000);
}

function renderExpired(container, order, onPaid) {
    newScreen();
    renderRetry(container, 'O tempo do PIX acabou. Se você já pagou, toque no botão: confirmamos o pagamento.',
        'Gerar novo PIX', () => requestCharge(container, order, onPaid));
}

function renderMessage(container, text) {
    container.innerHTML = '';
    container.append(createElement('p', { className: 'step__subtitle' }, [text]));
}

function renderRetry(container, text, buttonLabel, onRetry) {
    // Cada botão vale um clique: toques repetidos não disparam requisições repetidas.
    let used = false;
    const onClick = () => {
        if (used) return;
        used = true;
        onRetry();
    };
    container.innerHTML = '';
    container.append(
        createElement('h2', { className: 'step__title' }, [text]),
        createElement('button', { className: 'btn btn--primary pix__copy', type: 'button', onClick }, [buttonLabel]),
        ...leaveOption(container),
    );
}

/** Botão para sair do PIX e fazer outro pedido; só existe quando a tela foi montada com uma saída. */
function leaveOption(container) {
    if (!exit.leave) return [];
    return [createElement('button', {
        className: 'btn btn--secondary pix__leave',
        type: 'button',
        onClick: () => confirmLeave(container),
    }, ['Fazer outro pedido'])];
}

/**
 * Sair não cancela nem cria cobrança: só deixa de acompanhar este pedido neste aparelho. Por isso o primeiro toque
 * apenas pergunta, e quem já pagou é orientado a voltar, para ver a confirmação.
 */
function confirmLeave(container) {
    const { leave, order, onPaid } = exit;
    newScreen();
    let used = false;
    const once = (action) => () => {
        if (used) return;
        used = true;
        action();
    };
    container.innerHTML = '';
    container.append(
        createElement('h2', { className: 'step__title' }, ['Sair deste pagamento?']),
        createElement('p', { className: 'step__subtitle' }, [
            `O pedido ${order.orderCode} só vai para a cozinha depois do pagamento. `
            + 'Se você já pagou, volte ao pagamento para ver a confirmação.',
        ]),
        createElement('button', {
            className: 'btn btn--primary pix__copy',
            type: 'button',
            onClick: once(() => resume(container, order, onPaid)),
        }, ['Voltar ao pagamento']),
        createElement('button', {
            className: 'btn btn--secondary pix__leave',
            type: 'button',
            onClick: once(() => { newScreen(); leave(); }),
        }, ['Sair e fazer outro pedido']),
    );
}

async function copyCode(code, feedback) {
    feedback.textContent = (await writeToClipboard(code))
        ? 'Código copiado!'
        : 'Não foi possível copiar. Toque e segure no código para copiar.';
}

async function writeToClipboard(text) {
    try {
        await navigator.clipboard.writeText(text);
        return true;
    } catch {
        return legacyCopy(text);
    }
}

function legacyCopy(text) {
    const area = document.createElement('textarea');
    area.value = text;
    area.style.cssText = 'position:fixed;opacity:0';
    document.body.append(area);
    area.select();
    try {
        return document.execCommand('copy');
    } catch {
        return false;
    } finally {
        area.remove();
    }
}

function formatClock(totalSeconds) {
    return `${Math.floor(totalSeconds / 60)}:${String(totalSeconds % 60).padStart(2, '0')}`;
}

/** Encerra os timers da tela anterior e invalida as consultas que ela deixou em andamento. */
function newScreen() {
    clearTimeout(pollTimer);
    clearInterval(countdownTimer);
    pollTimer = null;
    countdownTimer = null;
    screen += 1;
    return screen;
}
