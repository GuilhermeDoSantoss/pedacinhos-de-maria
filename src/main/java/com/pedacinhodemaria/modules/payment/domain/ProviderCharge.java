package com.pedacinhodemaria.modules.payment.domain;

/**
 * Dados de uma cobrança criada no provedor, como o domínio os guarda. providerTransactionId é o id da order
 * no provedor, nunca o paymentId interno.
 */
public record ProviderCharge(String providerTransactionId, String qrCode, String copyPaste, String checkoutUrl) {

    public ProviderCharge(String providerTransactionId, String qrCode, String copyPaste) {
        this(providerTransactionId, qrCode, copyPaste, null);
    }
}
