package com.pedacinhodemaria.modules.payment.gateway;

/**
 * Declara se o gateway consegue, de fato, criar cobranças válidas para clientes neste momento. É um contrato
 * separado de PaymentGateway: a interface do provedor descreve operações, e este contrato descreve se as
 * pré-condições do provedor estão atendidas pelo fluxo da aplicação.
 */
public interface ChargeCreationReadiness {

    boolean canCreateCharges();

    /** Motivo legível, sem dados sensíveis, quando canCreateCharges() é false. */
    String unavailableReason();
}
