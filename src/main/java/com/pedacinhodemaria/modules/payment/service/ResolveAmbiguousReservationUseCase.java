package com.pedacinhodemaria.modules.payment.service;

import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.domain.ProviderCharge;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGateway;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayStatus;
import com.pedacinhodemaria.modules.payment.repository.PaymentReservationRepository;
import com.pedacinhodemaria.shared.exception.PaymentNotAllowedException;
import com.pedacinhodemaria.shared.exception.PaymentNotFoundException;
import com.pedacinhodemaria.shared.exception.PaymentVerificationException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;

/**
 * Únicos caminhos que tiram uma reserva da quarentena (CREATED sem cobrança identificada). Ambos exigem
 * evidência: o provedor responde sobre a cobrança (adoção) ou uma pessoa atesta, com referência, que
 * verificou no provedor que nenhuma cobrança existe. Tempo decorrido, timeout ou ausência de
 * providerTransactionId nunca bastam.
 *
 * Não há endpoint HTTP para estes casos de uso: o ponto de entrada é o PaymentOperationsRunner, ativo só com o
 * perfil p4-ops (ver o procedimento operacional).
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ResolveAmbiguousReservationUseCase {

    private static final String EXPECTED_CURRENCY = "BRL";
    private static final String NOT_AMBIGUOUS_MESSAGE = "Esta reserva não está aguardando identificação no provedor.";

    private final PaymentReservationRepository reservations;
    private final PaymentGateway paymentGateway;
    private final Clock clock;

    /**
     * Liga a reserva a uma cobrança que existe no provedor. O provedor precisa confirmar mesma referência
     * (paymentId), mesmo valor e moeda. A cobrança adotada nasce com prazo vencido: nunca é entregue ao
     * cliente e é encerrada (ou reconhecida como paga) pela reconciliação.
     */
    public Payment adoptProviderCharge(String paymentId, String providerTransactionId) {
        Payment payment = reservations.findByPaymentId(paymentId).orElseThrow(() -> new PaymentNotFoundException(paymentId));
        if (!payment.isReservationUnresolved()) {
            throw new PaymentNotAllowedException(NOT_AMBIGUOUS_MESSAGE);
        }
        if (providerTransactionId == null || providerTransactionId.isBlank()) {
            throw new PaymentVerificationException(paymentId);
        }

        PaymentGatewayStatus remote = paymentGateway.fetchPayment(providerTransactionId);
        // Adoção financeira exige evidência inequívoca: nenhum campo ausente conta como válido.
        boolean confirmed = remote != null && remote.state() != null
                && providerTransactionId.equals(remote.providerTransactionId())
                && paymentId.equals(remote.externalReference())
                && remote.amount() != null && payment.getAmount().compareTo(remote.amount()) == 0
                && EXPECTED_CURRENCY.equals(remote.currency());
        if (!confirmed) {
            log.warn("PAYMENT_ADOPTION_REJECTED paymentId={} chargeId={}", paymentId, providerTransactionId);
            throw new PaymentVerificationException(paymentId);
        }

        Payment adopted = reservations
                .completeByEvidence(paymentId, new ProviderCharge(providerTransactionId, null, null), clock.instant())
                .orElseThrow(() -> new PaymentNotAllowedException(NOT_AMBIGUOUS_MESSAGE));
        log.warn("PAYMENT_RESERVATION_ADOPTED paymentId={} chargeId={}", paymentId, providerTransactionId);
        return adopted;
    }

    /**
     * Revisão humana: depois de verificar no provedor todas as cobranças ligadas a esta referência, libera o
     * bloqueio por revisão e a intervenção. Cobranças extras ainda abertas continuam bloqueando até o
     * provedor confirmar o encerramento delas.
     */
    public Payment acknowledgeReview(String paymentId, String evidenceReference) {
        if (evidenceReference == null || evidenceReference.isBlank()) {
            throw new PaymentNotAllowedException("É obrigatório informar a referência da revisão.");
        }
        Instant now = clock.instant();
        Payment reviewed = reservations.mutate(paymentId, payment -> payment.acknowledgeReview(evidenceReference.trim(), now));
        log.warn("PAYMENT_REVIEW_ACKNOWLEDGED paymentId={}", paymentId);
        return reviewed;
    }

    /**
     * Encerra a reserva depois de uma pessoa verificar no provedor que nenhuma cobrança existe para a
     * referência. evidenceReference identifica essa verificação (ex.: protocolo ou data e responsável).
     */
    public Payment confirmNoChargeExists(String paymentId, String evidenceReference) {
        if (evidenceReference == null || evidenceReference.isBlank()) {
            throw new PaymentNotAllowedException("É obrigatório informar a referência da verificação no provedor.");
        }
        Instant now = clock.instant();
        try {
            Payment closed = reservations.mutate(paymentId,
                    payment -> payment.closeAmbiguousReservation(evidenceReference.trim(), now));
            log.warn("PAYMENT_RESERVATION_CLOSED_MANUALLY paymentId={}", paymentId);
            return closed;
        } catch (IllegalStateException ex) {
            throw new PaymentNotAllowedException(NOT_AMBIGUOUS_MESSAGE);
        }
    }
}
