package com.pedacinhodemaria.modules.payment.gateway;

import com.pedacinhodemaria.modules.payment.domain.PaymentEventType;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Implementação sandbox — sem chamada externa nenhuma.
 *
 * ATIVA POR PADRÃO: matchIfMissing = true garante que, enquanto
 * app.payment.provider não for setada, este continua sendo o único
 * PaymentGateway do sistema. Setar app.payment.provider=mercadopago desativa
 * este bean e ativa MercadoPagoPaymentGateway no lugar — nunca os dois ao mesmo
 * tempo (ver PaymentGatewaySelectionTest). Se a propriedade tiver qualquer outro
 * valor, nenhum PaymentGateway é criado e o contexto Spring falha ao subir
 * (fail-fast), preferível a cair silenciosamente em um provider não pretendido.
 *
 * Motivo de não restringir por @Profile: CreatePaymentUseCase depende de
 * PaymentGateway por injeção de construtor — sem nenhum candidato ativo, o
 * contexto falharia ao subir em qualquer ambiente. A mitigação é o log abaixo,
 * em WARN a cada boot em que este gateway estiver ativo.
 *
 * Cobranças ficam pendentes para sempre, a não ser que
 * app.payment.fake.approve-after-seconds seja > 0 (demonstração local): aí são
 * aprovadas depois desse tempo. O padrão 0 nunca aprova, para um deploy
 * esquecido neste gateway jamais liberar pedidos sem pagamento.
 */
@Component
@ConditionalOnProperty(name = "app.payment.provider", havingValue = "fake", matchIfMissing = true)
@Slf4j
public class FakePaymentGateway implements PaymentGateway {

    private static final int EXPIRATION_MINUTES = 30;

    private record FakeCharge(String paymentId, BigDecimal amount, Instant createdAt) {
    }

    private final Map<String, FakeCharge> charges = new ConcurrentHashMap<>();
    private final Set<String> cancelledCharges = ConcurrentHashMap.newKeySet();

    @Value("${app.payment.fake.approve-after-seconds:0}")
    private long approveAfterSeconds;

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
        Instant now = Instant.now();
        charges.put(fakeTransactionId, new FakeCharge(request.paymentId(), request.amount(), now));
        return new PaymentGatewayResponse(fakeTransactionId, fakeQrCode, fakeQrCode,
                now.plus(EXPIRATION_MINUTES, ChronoUnit.MINUTES));
    }

    @Override
    public PaymentGatewayStatus fetchPayment(String providerTransactionId) {
        FakeCharge charge = findCharge(providerTransactionId);
        return new PaymentGatewayStatus(providerTransactionId, charge.paymentId(), charge.amount(), "BRL",
                stateOf(providerTransactionId, charge));
    }

    /** Como no provedor real: uma cobrança já aprovada não pode mais ser cancelada. */
    @Override
    public PaymentGatewayStatus cancelPayment(String providerTransactionId) {
        FakeCharge charge = findCharge(providerTransactionId);
        if (!isApproved(charge)) {
            cancelledCharges.add(providerTransactionId);
        }
        return fetchPayment(providerTransactionId);
    }

    @Override
    public String providerName() {
        return "SANDBOX";
    }

    private FakeCharge findCharge(String providerTransactionId) {
        FakeCharge charge = charges.get(providerTransactionId);
        if (charge == null) {
            throw new PaymentGatewayInvalidResponseException("Cobrança desconhecida neste gateway sandbox");
        }
        return charge;
    }

    private PaymentEventType stateOf(String providerTransactionId, FakeCharge charge) {
        if (isApproved(charge)) {
            return PaymentEventType.PAYMENT_APPROVED;
        }
        return cancelledCharges.contains(providerTransactionId)
                ? PaymentEventType.PAYMENT_CANCELLED : PaymentEventType.PROVIDER_ACCEPTED;
    }

    private boolean isApproved(FakeCharge charge) {
        return approveAfterSeconds > 0 && Instant.now().isAfter(charge.createdAt().plusSeconds(approveAfterSeconds));
    }
}
