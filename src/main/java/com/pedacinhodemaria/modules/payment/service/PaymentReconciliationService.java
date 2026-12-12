package com.pedacinhodemaria.modules.payment.service;

import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.domain.PaymentEvent;
import com.pedacinhodemaria.modules.payment.domain.PaymentEventType;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGateway;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayException;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayStatus;
import com.pedacinhodemaria.shared.exception.PaymentConcurrencyException;
import com.pedacinhodemaria.shared.exception.PaymentVerificationException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Recupera cobranças ativas sem depender do webhook, sempre pela fonte autoritativa. Antes do prazo,
 * consulta o provedor; vencido o prazo de 5 minutos, CANCELA a cobrança no provedor e só encerra a
 * tentativa local se o provedor confirmar o estado resultante. Se o cancelamento não puder ser
 * confirmado, nada muda: a tentativa continua ativa, o cliente não recebe outra cobrança e uma
 * eventual aprovação tardia ainda é reconhecida.
 *
 * O prazo de 5 minutos (Payment.expiresAt) é só o gatilho do cancelamento: passar dele nunca prova que a
 * cobrança deixou de ser pagável no provedor, e por isso nunca muda o status por conta própria.
 *
 * Tentativa sem providerTransactionId (cobrança ainda sem identificação no provedor) é ignorada: não há o
 * que consultar nem cancelar, e consultar com identificador nulo não é uma consulta válida.
 *
 * Aplica o resultado pelo ProcessPaymentEventUseCase, o mesmo do pipeline, com ids de evento no formato
 * do webhook ({orderId}:{tipo}), então os dois caminhos se deduplicam. É chamado quando o cliente consulta
 * ou pede nova cobrança, sem agendador. Limita a uma ida ao provedor a cada 10 s por pagamento (memória
 * local, suficiente para uma instância) e nunca propaga falha: reconciliar é best effort.
 *
 * Cobranças extras (OrphanCharge) são reencaminhadas ao OrphanChargeNeutralizer, inclusive quando a
 * tentativa principal já terminou: uma cobrança extra aberta continua pagável e bloqueia nova cobrança.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PaymentReconciliationService {

    private static final Duration MIN_INTERVAL = Duration.ofSeconds(10);

    private final PaymentGateway paymentGateway;
    private final ProcessPaymentEventUseCase processPaymentEventUseCase;
    private final OrphanChargeNeutralizer orphanChargeNeutralizer;

    private final Map<String, Instant> lastCheckByPayment = new ConcurrentHashMap<>();

    public void reconcile(Payment payment) {
        Instant now = Instant.now();
        resolveOrphansIfAny(payment, now);
        if (!payment.isActive() || !hasProviderReference(payment) || !acquireCheckSlot(payment.getPaymentId(), now)) {
            return;
        }
        try {
            PaymentGatewayStatus remote = payment.isPastDeadline(now)
                    ? paymentGateway.cancelPayment(payment.getProviderTransactionId())
                    : paymentGateway.fetchPayment(payment.getProviderTransactionId());
            if (remote.state() != PaymentEventType.PROVIDER_ACCEPTED) {
                processPaymentEventUseCase.execute(payment.getPaymentId(), toEvent(payment, remote.state(), now));
            }
        } catch (PaymentGatewayException | PaymentVerificationException | PaymentConcurrencyException ex) {
            log.warn("PAYMENT_RECONCILE_FAILED paymentId={} reason={}", payment.getPaymentId(), ex.getClass().getSimpleName());
        }
    }

    private void resolveOrphansIfAny(Payment payment, Instant now) {
        if (!payment.hasUnresolvedOrphans() || !acquireCheckSlot("orphans:" + payment.getPaymentId(), now)) {
            return;
        }
        orphanChargeNeutralizer.resolvePending(payment);
    }

    private boolean hasProviderReference(Payment payment) {
        String reference = payment.getProviderTransactionId();
        return reference != null && !reference.isBlank();
    }

    private PaymentEvent toEvent(Payment payment, PaymentEventType type, Instant now) {
        return PaymentEvent.builder()
                .providerEventId(payment.getProviderTransactionId() + ":" + type)
                .type(type).occurredAt(now).receivedAt(now).build();
    }

    private boolean acquireCheckSlot(String paymentId, Instant now) {
        lastCheckByPayment.values().removeIf(checkedAt -> checkedAt.plus(MIN_INTERVAL).isBefore(now));
        boolean[] acquired = {false};
        lastCheckByPayment.compute(paymentId, (id, previous) -> {
            acquired[0] = previous == null || !previous.plus(MIN_INTERVAL).isAfter(now);
            return acquired[0] ? now : previous;
        });
        return acquired[0];
    }
}
