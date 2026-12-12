/**
 * Autorização para o aviso de "pedido pronto" por WhatsApp.
 *
 * O backend é a fonte de verdade: só um "sim" explícito (true) com a versão do texto que o cliente viu conta como
 * autorização; qualquer outra coisa significa que o cliente não autorizou, e o pedido segue normalmente.
 * Se o texto exibido em index.html mudar, mude também a versão aqui e no backend (WhatsAppConsent).
 * Preencher o telefone nunca autoriza nada, e nada disso é guardado no navegador entre pedidos.
 */

export const WHATSAPP_CONSENT_TEXT_VERSION = 'v1';
export const WHATSAPP_CONSENT_TEXT = 'Quero receber pelo WhatsApp um aviso do Pedacinhos de Maria quando meu pedido estiver pronto para retirada.';

/**
 * Campos de consentimento do POST /orders. Só pedido para viagem pode autorizar (é o único com telefone), e só
 * quando a caixa foi marcada; a versão do texto só vai junto de uma autorização.
 */
export function whatsappConsentFields({ orderType, whatsappOptIn }) {
    const granted = orderType === 'TAKEAWAY' && whatsappOptIn === true;
    return {
        whatsappOptIn: granted,
        whatsappConsentTextVersion: granted ? WHATSAPP_CONSENT_TEXT_VERSION : null,
    };
}
