package com.pedacinhodemaria.modules.payment.gateway;

import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

/**
 * Gateway usado quando nenhum provedor foi selecionado. Mantém a aplicação de pé (pedidos presenciais, cozinha
 * e administração seguem normais) e garante que nenhuma cobrança online seja criada nem confirmada.
 */
@Component
@ConditionalOnExpression("'${app.payment.provider:}'.trim().isEmpty() or '${app.payment.provider:}'.trim().equalsIgnoreCase('none')")
public class UnavailablePaymentGateway implements PaymentGateway, ChargeCreationReadiness {

    static final String MESSAGE = "Nenhum provedor de pagamento está configurado";

    @Override
    public PaymentGatewayResponse createPayment(PaymentGatewayRequest request) {
        throw new PaymentGatewayUnavailableException(MESSAGE);
    }

    @Override
    public PaymentGatewayStatus fetchPayment(String providerTransactionId) {
        throw new PaymentGatewayUnavailableException(MESSAGE);
    }

    @Override
    public PaymentGatewayStatus cancelPayment(String providerTransactionId) {
        throw new PaymentGatewayUnavailableException(MESSAGE);
    }

    @Override
    public String providerName() {
        return "NONE";
    }

    @Override
    public boolean canCreateCharges() {
        return false;
    }

    @Override
    public String unavailableReason() {
        return MESSAGE;
    }
}
