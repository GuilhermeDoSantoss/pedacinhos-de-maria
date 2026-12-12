import { show, hide } from '../utils/domHelpers.js';
import { AVAILABILITY } from '../utils/paymentAvailability.js';

const CHECKING = 'checking';

const MESSAGES = {
    [CHECKING]: 'Verificando o pagamento online…',
    [AVAILABILITY.UNAVAILABLE]: 'O pagamento online está indisponível no momento. Você pode pagar no balcão.',
    [AVAILABILITY.UNKNOWN]: 'Não foi possível verificar o pagamento online agora. Você pode pagar no balcão.',
};

/**
 * Mostra a opção de PIX online só quando o backend diz que ela pode ser processada. Enquanto não há resposta, e em
 * qualquer resposta que não seja "disponível", o botão fica desabilitado com uma mensagem simples; o pagamento no
 * balcão não passa por aqui. Quando duas verificações se cruzam, vale a última.
 */
export function createOnlinePaymentOption({ button, note, checker }) {
    let latest = 0;

    function render(state) {
        const available = state === AVAILABILITY.AVAILABLE;
        button.disabled = !available;
        button.setAttribute('aria-disabled', String(!available));
        if (available) {
            note.textContent = '';
            hide(note);
        } else {
            note.textContent = MESSAGES[state];
            show(note);
        }
    }

    /** Ao entrar na tela de pagamento: mostra o último resultado conhecido (ou "verificando") e atualiza. */
    async function refresh() {
        const mine = ++latest;
        render(checker.peek() ?? CHECKING);
        const state = await checker.check();
        if (mine === latest) render(state);
        return state;
    }

    /** Antes de uma operação online: true só se o PIX está disponível agora; reconsulta quando o resultado é antigo. */
    async function ensureAvailable() {
        const mine = ++latest;
        const state = await checker.check();
        if (mine === latest) render(state);
        return state === AVAILABILITY.AVAILABLE;
    }

    return { refresh, ensureAvailable };
}
