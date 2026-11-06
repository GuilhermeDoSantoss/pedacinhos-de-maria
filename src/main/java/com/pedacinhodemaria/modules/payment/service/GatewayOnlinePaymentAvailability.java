package com.pedacinhodemaria.modules.payment.service;

import com.pedacinhodemaria.config.PaymentProviderSelection;
import com.pedacinhodemaria.modules.payment.gateway.ChargeCreationReadiness;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGateway;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * O pagamento online está disponível quando o gateway ativo declara que consegue criar cobranças. Um gateway
 * que não declara essa capacidade é tratado como indisponível: na dúvida, o PIX fica fechado.
 *
 * <p>Depende de PaymentProviderSelection para que a validação da seleção do provedor faça parte da cadeia
 * obrigatória de qualquer contexto que crie cobranças.
 */
@Component
@Slf4j
public class GatewayOnlinePaymentAvailability implements OnlinePaymentAvailability {

    private final PaymentGateway gateway;

    public GatewayOnlinePaymentAvailability(PaymentGateway gateway, PaymentProviderSelection selection) {
        this.gateway = gateway;
        log.warn("PAYMENT_ONLINE_AVAILABILITY provider={} available={} reason={}",
                selection.provider(), isAvailable(), unavailableReason());
    }

    @Override
    public boolean isAvailable() {
        return gateway instanceof ChargeCreationReadiness readiness && readiness.canCreateCharges();
    }

    private String unavailableReason() {
        if (gateway instanceof ChargeCreationReadiness readiness) {
            return readiness.canCreateCharges() ? "-" : readiness.unavailableReason();
        }
        return "gateway sem declaração de capacidade";
    }
}
