// CAMINHO: src/main/java/com/pedacinhodemaria/modules/payment/gateway/FakePaymentGateway.java
package com.pedacinhodemaria.modules.payment.gateway;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/**
 * Implementação sandbox — sem chamada externa nenhuma.
 *
 * ATIVA POR PADRÃO: matchIfMissing = true garante que, enquanto
 * app.payment.provider não for setada, este continua sendo o único
 * PaymentGateway do sistema — exatamente o comportamento de antes desta
 * propriedade existir (Fase 1/2), sem exigir nenhuma configuração nova.
 * Setar app.payment.provider=mercadopago desativa este bean e ativa
 * MercadoPagoPaymentGateway no lugar — nunca os dois ao mesmo tempo (ver
 * PaymentGatewaySelectionTest). Se a propriedade tiver qualquer outro
 * valor, nenhum PaymentGateway é criado e o contexto Spring falha ao
 * subir — comportamento intencional (fail-fast), preferível a cair
 * silenciosamente em um provider não pretendido.
 *
 * Motivo original de não restringir por @Profile("dev"/"test") continua
 * válido: CreatePaymentUseCase depende de PaymentGateway por injeção de
 * construtor — sem nenhum candidato ativo, o contexto Spring falharia ao
 * subir em qualquer ambiente. A mitigação continua sendo o log abaixo,
 * em WARN a cada boot em que este gateway estiver ativo.
 */
@Component
@ConditionalOnProperty(name = "app.payment.provider", havingValue = "fake", matchIfMissing = true)
@Slf4j
public class FakePaymentGateway implements PaymentGateway {

    private static final int EXPIRATION_MINUTES = 30;

    @PostConstruct
    void warnAboutSandboxUsage() {
        log.warn("PAYMENT_GATEWAY_SANDBOX_ACTIVE — nenhum pagamento real está sendo processado; "
                + "FakePaymentGateway é o PaymentGateway ativo neste ambiente (app.payment.provider "
                + "ausente ou igual a 'fake'). Isto é esperado até app.payment.provider=mercadopago "
                + "ser configurado com um Access Token real.");
    }

    @Override
    public PaymentGatewayResponse createPayment(PaymentGatewayRequest request) {
        String fakeTransactionId = "FAKE-" + UUID.randomUUID();
        String fakeQrCode = "00020126FAKE-PIX-" + request.paymentId();
        Instant expiresAt = Instant.now().plus(EXPIRATION_MINUTES, ChronoUnit.MINUTES);
        return new PaymentGatewayResponse(fakeTransactionId, fakeQrCode, fakeQrCode, expiresAt);
    }

    @Override
    public String providerName() {
        return "SANDBOX";
    }
}
