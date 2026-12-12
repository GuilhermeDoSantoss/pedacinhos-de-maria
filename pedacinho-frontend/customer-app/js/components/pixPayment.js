import { createElement, formatCurrency } from '../utils/domHelpers.js';
import { createPayment, fetchPayment, ApiRequestError } from '../api/orderApi.js';
import { isSafeCheckoutUrl, openCheckout } from '../utils/checkoutUrl.js';
import { savePendingCheckout } from '../utils/pendingCheckout.js';

const POLL_INTERVAL_MS = 4_000;
const REDIRECT_DELAY_MS = 1_500;
const FAILED_STATUSES = new Set(['EXPIRED', 'FAILED', 'CANCELLED']);

let pollTimer = null;
let countdownTimer = null;
let redirectTimer = null;

/**
 * Tela de pagamento PIX do pedido online. O pagamento é concluído no checkout do Mercado Pago: a tela leva o
 * cliente até lá, mostra a contagem dos 5 minutos e espera a confirmação do backend. Só o backend decide que o
 * pagamento foi feito: voltar do checkout, ou abrir a página de sucesso, não confirma nada — aqui o cliente apenas
 * consulta. `onPaid` roda quando o pagamento está confirmado e o pedido, liberado.
 */
export function startPixPayment(container, order, onPaid) {
    stopTimers();
    requestCharge(container, order, onPaid);
}

/**
 * Cliente de volta do checkout (ou com a página recarregada): só CONSULTA a cobrança existente, nunca cria outra
 * e nunca redireciona sozinho.
 */
export async function resumePixPayment(container, order, onPaid) {
    stopTimers();
    renderMessage(container, 'Consultando o seu pagamento...');
    try {
        handlePayment(container, order, await fetchPayment(order.orderCode), onPaid, false);
    } catch (err) {
        console.warn('Falha ao consultar o pagamento', err);
        renderRetry(container, 'Não conseguimos consultar o seu pagamento agora.', 'Tentar de novo',
            () => resumePixPayment(container, order, onPaid));
    }
}

async function requestCharge(container, order, onPaid) {
    stopTimers();
    renderMessage(container, 'Preparando o seu pagamento...');
    try {
        handlePayment(container, order, await createPayment(order.orderCode), onPaid, true);
    } catch (err) {
        console.error('Falha ao gerar o pagamento:', err);
        renderRetry(container, chargeErrorMessage(err), 'Tentar de novo', () => requestCharge(container, order, onPaid));
    }
}

function chargeErrorMessage(err) {
    if (err instanceof ApiRequestError && err.apiError?.message) {
        return err.apiError.message;
    }
    return 'Não conseguimos gerar o PIX agora.';
}

function handlePayment(container, order, payment, onPaid, redirectNow) {
    if (payment.status === 'PAID') {
        stopTimers();
        onPaid();
    } else if (FAILED_STATUSES.has(payment.status)) {
        renderExpired(container, order, onPaid);
    } else if (payment.checkoutUrl) {
        renderCheckout(container, order, payment, onPaid, redirectNow);
        pollTimer = setInterval(() => poll(container, order, onPaid), POLL_INTERVAL_MS);
    } else {
        renderCharge(container, order, payment, onPaid);
        pollTimer = setInterval(() => poll(container, order, onPaid), POLL_INTERVAL_MS);
    }
}

async function poll(container, order, onPaid) {
    try {
        const payment = await fetchPayment(order.orderCode);
        if (payment.status === 'PAID' || FAILED_STATUSES.has(payment.status)) {
            stopTimers();
            handlePayment(container, order, payment, onPaid, false);
        }
    } catch (err) {
        console.warn('Falha ao consultar o pagamento, tentando de novo em instantes', err);
    }
}

function renderCheckout(container, order, payment, onPaid, redirectNow) {
    if (!isSafeCheckoutUrl(payment.checkoutUrl)) {
        renderRetry(container, 'Não foi possível abrir o pagamento com segurança.', 'Consultar de novo',
            () => resumePixPayment(container, order, onPaid));
        return;
    }
    savePendingCheckout(order.orderCode);

    const goButton = createElement('button', {
        className: 'btn btn--primary pix__copy',
        type: 'button',
        onClick: () => openCheckout(payment.checkoutUrl),
    }, [redirectNow ? 'Ir para o pagamento' : 'Voltar ao pagamento']);
    const countdown = createElement('p', { className: 'pix__countdown' }, []);
    const status = createElement('p', { className: 'pix__status' }, ['Aguardando o pagamento...']);
    status.setAttribute('aria-live', 'polite');

    container.innerHTML = '';
    container.append(
        createElement('h2', { className: 'step__title' }, ['Pague com PIX']),
        createElement('p', { className: 'step__subtitle' }, [`Pedido ${order.orderCode} · ${formatCurrency(payment.amount)}`]),
        createElement('p', { className: 'step__subtitle' }, [redirectNow
            ? 'Você será levado ao Mercado Pago para concluir o pagamento por PIX.'
            : 'Se você já pagou, aguarde: confirmamos o pagamento automaticamente. Se ainda não pagou, volte ao pagamento.']),
        goButton,
        countdown,
        status,
        createElement('p', { className: 'step__subtitle' }, ['Quando o pagamento for confirmado, seu pedido segue para a cozinha.']),
    );
    startCountdown(countdown, payment, () => renderExpired(container, order, onPaid));
    if (redirectNow) {
        redirectTimer = setTimeout(() => openCheckout(payment.checkoutUrl), REDIRECT_DELAY_MS);
    }
}

function renderCharge(container, order, payment, onPaid) {
    const copyButton = createElement('button', {
        className: 'btn btn--primary pix__copy',
        type: 'button',
        onClick: () => copyCode(payment.copyPaste, copyButton),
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
        createElement('p', { className: 'pix__code' }, [payment.copyPaste]),
        copyButton,
        countdown,
        status,
        createElement('p', { className: 'step__subtitle' }, ['Quando o pagamento for confirmado, seu pedido segue para a cozinha.']),
    );
    startCountdown(countdown, payment, () => renderExpired(container, order, onPaid));
}

function startCountdown(element, payment, onExpired) {
    // Prazo real de expiração do backend. O teto (agora + validade) evita mostrar tempo absurdo quando o
    // relógio do aparelho está atrasado; o polling corrige qualquer diferença, pois o backend decide.
    const validityMs = Date.parse(payment.expiresAt) - Date.parse(payment.createdAt);
    const deadline = Math.min(Date.parse(payment.expiresAt), Date.now() + validityMs);
    const update = () => {
        const remainingSeconds = Math.max(0, Math.ceil((deadline - Date.now()) / 1000));
        element.textContent = `Você tem ${formatClock(remainingSeconds)} para pagar`;
        if (remainingSeconds === 0) {
            stopTimers();
            onExpired();
        }
    };
    update();
    countdownTimer = setInterval(update, 1_000);
}

function renderExpired(container, order, onPaid) {
    stopTimers();
    renderRetry(container, 'O tempo do PIX acabou. Se você já pagou, toque no botão: confirmamos o pagamento.',
        'Gerar novo PIX', () => requestCharge(container, order, onPaid));
}

function renderMessage(container, text) {
    container.innerHTML = '';
    container.append(createElement('p', { className: 'step__subtitle' }, [text]));
}

function renderRetry(container, text, buttonLabel, onRetry) {
    container.innerHTML = '';
    container.append(
        createElement('h2', { className: 'step__title' }, [text]),
        createElement('button', { className: 'btn btn--primary pix__copy', type: 'button', onClick: onRetry }, [buttonLabel]),
    );
}

async function copyCode(code, button) {
    button.textContent = (await writeToClipboard(code)) ? 'Código copiado!' : 'Toque e segure no código para copiar';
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

function stopTimers() {
    clearInterval(pollTimer);
    clearInterval(countdownTimer);
    clearTimeout(redirectTimer);
    pollTimer = null;
    countdownTimer = null;
    redirectTimer = null;
}
