package com.pedacinhodemaria.modules.order.domain;

import org.springframework.data.annotation.PersistenceCreator;

import java.time.Instant;
import java.util.Set;

/**
 * Evidência de que o cliente autorizou, ao fazer o pedido, receber UM aviso por WhatsApp quando ele estiver
 * pronto para retirada. A existência do objeto no pedido É a autorização; sem ele (pedidos antigos, recusa,
 * campo ausente ou inválido) o cliente não autorizou e nada é enviado.
 *
 * Só guarda o necessário para comprovar a decisão: o instante é do relógio do servidor, a origem é fixa e a
 * versão identifica o texto que o cliente viu. O telefone continua só no pedido, e nada aqui serve a marketing.
 *
 * Textos por versão (a tela do Customer App precisa exibir exatamente o texto da versão que envia):
 *   v1: "Quero receber pelo WhatsApp um aviso do Pedacinhos de Maria quando meu pedido estiver pronto para retirada."
 */
public final class WhatsAppConsent {

    public static final String SOURCE_CUSTOMER_APP = "CUSTOMER_APP";
    public static final String TEXT_VERSION_V1 = "v1";

    /** Versões de texto conhecidas. Uma versão desconhecida significa que o servidor não sabe o que o cliente viu. */
    private static final Set<String> KNOWN_TEXT_VERSIONS = Set.of(TEXT_VERSION_V1);

    private final Instant grantedAt;
    private final String source;
    private final String textVersion;

    @PersistenceCreator
    public WhatsAppConsent(Instant grantedAt, String source, String textVersion) {
        this.grantedAt = grantedAt;
        this.source = source;
        this.textVersion = textVersion;
    }

    public Instant getGrantedAt() {
        return grantedAt;
    }

    public String getSource() {
        return source;
    }

    public String getTextVersion() {
        return textVersion;
    }

    /**
     * Confere se este registro, lido do banco, ainda é uma evidência íntegra para avisar o cliente do pedido: o pedido
     * é para viagem, o instante foi gravado, a origem é a única conhecida e a versão do texto é uma das que o servidor
     * conhece. Documento antigo, incompleto ou inconsistente falha aqui e nada é enviado. É a mesma regra que
     * {@link #evaluate} aplica na criação, por isso a decisão de enviar não repete critérios no caso de uso.
     */
    public boolean isValidEvidenceFor(OrderType orderType) {
        return orderType == OrderType.TAKEAWAY
                && grantedAt != null
                && SOURCE_CUSTOMER_APP.equals(source)
                && textVersion != null
                && KNOWN_TEXT_VERSIONS.contains(textVersion);
    }

    /**
     * Decide se há autorização válida. Só um "sim" explícito (TRUE), com versão de texto conhecida, em pedido para
     * viagem e com telefone, vira consentimento. Qualquer outra combinação devolve null: o cliente simplesmente
     * não autorizou, e isso nunca impede o pedido.
     */
    public static WhatsAppConsent evaluate(Boolean optIn, String textVersion, OrderType orderType,
                                           boolean hasPhoneNumber, Instant now) {
        if (!Boolean.TRUE.equals(optIn) || textVersion == null || !KNOWN_TEXT_VERSIONS.contains(textVersion)) {
            return null;
        }
        if (orderType != OrderType.TAKEAWAY || !hasPhoneNumber) {
            return null;
        }
        return new WhatsAppConsent(now, SOURCE_CUSTOMER_APP, textVersion);
    }
}
