package com.pedacinhodemaria.modules.payment.service;

import com.pedacinhodemaria.config.PaymentProviderSelection;
import com.pedacinhodemaria.modules.payment.gateway.ChargeCreationReadiness;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGateway;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * O pagamento online está disponível quando duas condições valem juntas: o operador autorizou a criação de
 * cobranças novas (PaymentProviderSelection) e o gateway ativo declara que consegue criá-las. Um gateway que
 * não declara essa capacidade é tratado como indisponível: na dúvida, o PIX fica fechado.
 *
 * <p>A disponibilidade só governa a criação. Consultar, cancelar e reconciliar cobranças existentes dependem
 * apenas de haver um provedor selecionado.
 *
 * <p>Depende de PaymentProviderSelection para que a validação da seleção do provedor faça parte da cadeia
 * obrigatória de qualquer contexto que crie cobranças.
 */
@Component
@Slf4j
public class GatewayOnlinePaymentAvailability implements OnlinePaymentAvailability {

    private final PaymentGateway gateway;
    private final PaymentProviderSelection selection;

    public GatewayOnlinePaymentAvailability(PaymentGateway gateway, PaymentProviderSelection selection) {
        this.gateway = gateway;
        this.selection = selection;
        log.warn("PAYMENT_ONLINE_AVAILABILITY provider={} available={} reason={}",
                selection.provider(), isAvailable(), unavailableReason());
    }

    @Override
    public boolean isAvailable() {
        return selection.creationAuthorized()
                && gateway instanceof ChargeCreationReadiness readiness && readiness.canCreateCharges();
    }

    private String unavailableReason() {
        if (!selection.creationAuthorized()) {
            return "criação de cobranças não autorizada";
        }
        if (gateway instanceof ChargeCreationReadiness readiness) {
            return readiness.canCreateCharges() ? "-" : readiness.unavailableReason();
        }
        return "gateway sem declaração de capacidade";
    }
}
