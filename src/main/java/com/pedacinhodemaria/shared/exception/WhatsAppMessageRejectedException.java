package com.pedacinhodemaria.shared.exception;

import org.springframework.http.HttpStatus;

/**
 * A API do WhatsApp respondeu e recusou a mensagem. A mensagem NÃO foi aceita, então tentar de novo não
 * duplica nada. providerCode é o código de erro da Meta (ou o status HTTP), só para diagnóstico em log e
 * persistência; o texto devolvido ao cliente HTTP depende só da categoria e nunca cita código nem texto da Meta.
 */
public class WhatsAppMessageRejectedException extends BusinessException {

    /** Grupo do erro, para orientar quem opera: o que fazer é diferente em cada um. */
    public enum Category {
        /** Credencial, permissão, conta restrita, número de envio ou cobrança: exige ajuste técnico. */
        CONFIGURATION("A conexão do restaurante com o WhatsApp precisa de ajuste. Avise a equipe técnica. "
                + "O aviso não foi enviado."),
        /** Template inexistente, não aprovado, pausado ou com parâmetros incorretos. */
        TEMPLATE("O modelo de mensagem do WhatsApp não está disponível (não aprovado, pausado ou incorreto). "
                + "Avise a equipe técnica. O aviso não foi enviado."),
        /** Limite de envios ou de vazão: tentar depois resolve. */
        THROTTLED("O WhatsApp limitou os envios por agora. Aguarde alguns minutos e tente de novo. "
                + "O aviso não foi enviado."),
        /** O número do cliente não recebe a mensagem. */
        RECIPIENT("O WhatsApp não conseguiu enviar para este número. Confirme o telefone com o cliente. "
                + "O aviso não foi enviado."),
        /** Qualquer outra recusa. */
        OTHER("O WhatsApp recusou a mensagem. O aviso não foi enviado. Avise a equipe técnica se isso se repetir.");

        private final String userMessage;

        Category(String userMessage) {
            this.userMessage = userMessage;
        }

        String userMessage() {
            return userMessage;
        }
    }

    private final String providerCode;
    private final Category category;

    public WhatsAppMessageRejectedException(String providerCode) {
        this(providerCode, Category.OTHER);
    }

    public WhatsAppMessageRejectedException(String providerCode, Category category) {
        super(category.userMessage());
        this.providerCode = providerCode;
        this.category = category;
    }

    public String getProviderCode() {
        return providerCode;
    }

    public Category getCategory() {
        return category;
    }

    @Override
    public HttpStatus getHttpStatus() {
        return HttpStatus.BAD_GATEWAY;
    }
}
