package com.pedacinhodemaria.modules.payment.service;

import com.pedacinhodemaria.modules.payment.domain.InterventionReason;
import com.pedacinhodemaria.modules.payment.domain.OrphanCharge;
import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.domain.PaymentEventType;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGateway;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayStatus;
import com.pedacinhodemaria.modules.payment.repository.PaymentReservationRepository;
import com.pedacinhodemaria.shared.exception.PaymentEvidencePersistenceException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.function.Consumer;

/**
 * Trata a cobrança extra que uma execução superada deixou no provedor.
 *
 * O cancelamento é uma TENTATIVA, nunca uma garantia: a cobrança pode já estar paga, o provedor pode
 * recusar o cancelamento ou não responder. Por isso:
 * 1. a cobrança é gravada como órfã ANTES de qualquer chamada de cancelamento;
 * 2. a gravação é repetida (PERSIST_ATTEMPTS vezes) e, se continuar falhando, a falha NÃO é engolida: o
 *    cancelamento ainda é tentado (reduz o risco), mas o método lança PaymentEvidencePersistenceException e
 *    registra o identificador em PAYMENT_ORPHAN_EVIDENCE_UNPERSISTED. O que já está gravado continua
 *    bloqueando nova cobrança (Payment.needsHumanReview), então nada depende de uma gravação posterior;
 * 3. só um estado final NÃO aprovado, confirmado pelo provedor com TODOS os identificadores conferidos
 *    (id da cobrança, referência, valor e moeda, nenhum ausente), a encerra;
 * 4. qualquer divergência ou campo ausente é ORPHAN_CHARGE_MISMATCH e NÃO registra estado: a cobrança segue
 *    em aberto. Cancelamento sem confirmação, cobrança ainda pagável ou aprovação marcam intervenção humana;
 * 5. a cobrança principal nunca é cancelada aqui: só entra o que difere de providerTransactionId, e nada é
 *    decidido enquanto a principal ainda é desconhecida.
 *
 * resolvePending (reconciliação) nunca lança: ali a cobrança já está gravada e a próxima consulta repete.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class OrphanChargeNeutralizer {

    static final int PERSIST_ATTEMPTS = 3;
    private static final long PERSIST_BACKOFF_MILLIS = 100;
    private static final String EXPECTED_CURRENCY = "BRL";

    private final PaymentGateway paymentGateway;
    private final PaymentReservationRepository reservations;
    private final Clock clock;

    /**
     * Registra a cobrança extra de forma durável e tenta neutralizá-la.
     *
     * @throws PaymentEvidencePersistenceException se o registro durável não foi possível
     */
    public void registerAndNeutralize(String paymentId, String chargeId) {
        Instant now = clock.instant();
        Payment registered;
        try {
            registered = persistWithRetry(paymentId, payment -> payment.addOrphanCandidate(chargeId, now));
        } catch (RuntimeException ex) {
            log.error("PAYMENT_ORPHAN_EVIDENCE_UNPERSISTED paymentId={} chargeId={} reason={}",
                    paymentId, chargeId, ex.getClass().getSimpleName());
            cancelBestEffort(chargeId);
            throw new PaymentEvidencePersistenceException();
        }
        log.error("PAYMENT_ORPHAN_CHARGE_REGISTERED paymentId={} chargeId={}", paymentId, chargeId);
        resolvePending(registered);
    }

    /** Tenta encerrar cada cobrança extra ainda em aberto. Sem principal conhecida, não faz nada. Nunca lança. */
    public void resolvePending(Payment payment) {
        if (payment.isReservationUnresolved()) {
            return;
        }
        for (OrphanCharge orphan : payment.pendingOrphans()) {
            try {
                neutralize(payment, orphan.getProviderTransactionId());
            } catch (RuntimeException ex) {
                log.error("PAYMENT_ORPHAN_RESOLVE_FAILED paymentId={} chargeId={} reason={}",
                        payment.getPaymentId(), orphan.getProviderTransactionId(), ex.getClass().getSimpleName());
            }
        }
    }

    private void neutralize(Payment payment, String chargeId) {
        String paymentId = payment.getPaymentId();
        PaymentGatewayStatus remote;
        try {
            remote = paymentGateway.cancelPayment(chargeId);
        } catch (RuntimeException ex) {
            log.error("PAYMENT_ORPHAN_CANCEL_UNCONFIRMED paymentId={} chargeId={} reason={}",
                    paymentId, chargeId, ex.getClass().getSimpleName());
            record(paymentId, chargeId, null, InterventionReason.ORPHAN_CHARGE_CANCEL_UNCONFIRMED);
            return;
        }

        if (!identifiersMatch(payment, chargeId, remote)) {
            log.error("PAYMENT_ORPHAN_CHARGE_MISMATCH paymentId={} chargeId={}", paymentId, chargeId);
            record(paymentId, chargeId, null, InterventionReason.ORPHAN_CHARGE_MISMATCH);
            return;
        }
        InterventionReason reason = interventionFor(remote.state());
        log.error("PAYMENT_ORPHAN_CHARGE_STATE paymentId={} chargeId={} providerState={} intervention={}",
                paymentId, chargeId, remote.state(), reason);
        record(paymentId, chargeId, remote.state(), reason);
    }

    /** Todos os identificadores essenciais precisam existir e coincidir; ausência é divergência. */
    private boolean identifiersMatch(Payment payment, String chargeId, PaymentGatewayStatus remote) {
        BigDecimal expected = payment.getAmount();
        return remote != null
                && remote.state() != null
                && chargeId.equals(remote.providerTransactionId())
                && payment.getPaymentId().equals(remote.externalReference())
                && expected != null && remote.amount() != null && expected.compareTo(remote.amount()) == 0
                && EXPECTED_CURRENCY.equals(remote.currency());
    }

    private InterventionReason interventionFor(PaymentEventType state) {
        return switch (state) {
            case PAYMENT_APPROVED -> InterventionReason.ORPHAN_CHARGE_APPROVED;
            case PROVIDER_ACCEPTED -> InterventionReason.ORPHAN_CHARGE_CANCEL_UNCONFIRMED;
            case PAYMENT_FAILED, PAYMENT_EXPIRED, PAYMENT_CANCELLED -> null;
        };
    }

    /** Grava o resultado; falhar aqui não perde nada: a cobrança já está registrada e a próxima consulta repete. */
    private void record(String paymentId, String chargeId, PaymentEventType state, InterventionReason reason) {
        Instant now = clock.instant();
        try {
            persistWithRetry(paymentId, payment -> {
                if (state != null) {
                    payment.recordOrphanState(chargeId, state, now);
                }
                if (reason != null) {
                    payment.flagIntervention(reason, now);
                }
            });
        } catch (RuntimeException ex) {
            log.error("PAYMENT_ORPHAN_RECORD_FAILED paymentId={} chargeId={} reason={}",
                    paymentId, chargeId, ex.getClass().getSimpleName());
        }
    }

    private void cancelBestEffort(String chargeId) {
        try {
            PaymentGatewayStatus remote = paymentGateway.cancelPayment(chargeId);
            log.error("PAYMENT_ORPHAN_CANCEL_ATTEMPTED_WITHOUT_RECORD chargeId={} providerState={}",
                    chargeId, remote == null ? null : remote.state());
        } catch (RuntimeException ex) {
            log.error("PAYMENT_ORPHAN_CANCEL_FAILED_WITHOUT_RECORD chargeId={} reason={}",
                    chargeId, ex.getClass().getSimpleName());
        }
    }

    private Payment persistWithRetry(String paymentId, Consumer<Payment> mutation) {
        RuntimeException last = null;
        for (int attempt = 1; attempt <= PERSIST_ATTEMPTS; attempt++) {
            try {
                return reservations.mutate(paymentId, mutation);
            } catch (RuntimeException ex) {
                last = ex;
                log.warn("PAYMENT_PERSIST_RETRY paymentId={} attempt={}/{} reason={}",
                        paymentId, attempt, PERSIST_ATTEMPTS, ex.getClass().getSimpleName());
                pause(attempt);
            }
        }
        throw last;
    }

    private void pause(int attempt) {
        if (attempt >= PERSIST_ATTEMPTS) {
            return;
        }
        try {
            Thread.sleep(PERSIST_BACKOFF_MILLIS * attempt);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
