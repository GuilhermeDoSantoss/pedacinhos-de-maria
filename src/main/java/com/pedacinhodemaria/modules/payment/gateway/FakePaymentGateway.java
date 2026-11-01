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
 *
 * Idempotente como o provedor real: repetir createPayment com o mesmo paymentId (a chave de idempotência)
 * devolve a MESMA cobrança, sem criar outra; a mesma chave com outro valor é um conflito, como no
 * provedor. Aqui a chave nunca expira, o que NÃO descreve o provedor real (retenção não comprovada).
 */
@Component
@ConditionalOnProperty(name = "app.payment.provider", havingValue = "fake", matchIfMissing = true)
@Slf4j
public class FakePaymentGateway implements PaymentGateway {

    private static final int EXPIRATION_MINUTES = 30;

    private record FakeCharge(String transactionId, String paymentId, BigDecimal amount, String qrCode,
                              Instant createdAt, Instant expiresAt) {
    }

    private final Map<String, FakeCharge> charges = new ConcurrentHashMap<>();
    private final Map<String, FakeCharge> chargesByIdempotencyKey = new ConcurrentHashMap<>();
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
        FakeCharge charge = chargesByIdempotencyKey.compute(request.paymentId(), (key, existing) -> {
            if (existing == null) {
                Instant now = Instant.now();
                FakeCharge created = new FakeCharge("FAKE-" + UUID.randomUUID(), request.paymentId(), request.amount(),
                        "00020126FAKE-PIX-" + request.paymentId(), now, now.plus(EXPIRATION_MINUTES, ChronoUnit.MINUTES));
                charges.put(created.transactionId(), created);
                return created;
            }
            if (existing.amount().compareTo(request.amount()) != 0) {
                throw new PaymentGatewayConflictException("Chave de idempotência já usada com outro valor");
            }
            return existing;
        });
        return new PaymentGatewayResponse(charge.transactionId(), charge.qrCode(), charge.qrCode(), charge.expiresAt());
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
