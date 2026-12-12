package com.pedacinhodemaria.modules.payment.support;

import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.domain.PaymentStatus;
import com.pedacinhodemaria.modules.payment.domain.ProviderCharge;
import com.pedacinhodemaria.modules.payment.repository.PaymentReservationRepository;
import com.pedacinhodemaria.shared.exception.PaymentNotFoundException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Dublê de teste com a MESMA semântica atômica do MongoPaymentReservationRepository: cada operação é
 * indivisível (synchronized), a chamada ao provedor acontece fora dela. A equivalência com o MongoDB real é
 * verificada por PaymentReservationMongoIT, que roda os mesmos cenários contra um MongoDB local descartável.
 */
public class InMemoryPaymentReservationRepository implements PaymentReservationRepository {

    private final Map<String, Payment> store = new LinkedHashMap<>();

    public synchronized List<Payment> all() {
        List<Payment> copies = new ArrayList<>();
        store.values().forEach(payment -> copies.add(copy(payment)));
        return copies;
    }

    @Override
    public synchronized ReservationResult reserve(Payment reservation) {
        Optional<Payment> active = store.values().stream()
                .filter(payment -> payment.getOrderCode().equals(reservation.getOrderCode()) && payment.isActive())
                .findFirst();
        if (active.isPresent()) {
            return new ReservationResult(copy(active.get()), false);
        }
        store.put(reservation.getPaymentId(), copy(reservation));
        return new ReservationResult(copy(reservation), true);
    }

    @Override
    public synchronized Optional<Payment> findByPaymentId(String paymentId) {
        return Optional.ofNullable(store.get(paymentId)).map(InMemoryPaymentReservationRepository::copy);
    }

    @Override
    public synchronized Optional<Payment> tryClaim(String paymentId, ClaimRequest request) {
        Payment payment = store.get(paymentId);
        if (payment == null || !payment.isReservationUnresolved()) {
            return Optional.empty();
        }
        if (payment.getCreationClaimUntil() != null && payment.getCreationClaimUntil().isAfter(request.now())) {
            return Optional.empty();
        }
        boolean first = payment.getCreationAttempts() == 0;
        boolean replay = !first && request.replayNotBefore() != null
                && payment.getFirstCreationAttemptAt() != null
                && !payment.getFirstCreationAttemptAt().isBefore(request.replayNotBefore());
        if (!first && !replay) {
            return Optional.empty();
        }
        Payment.PaymentBuilder builder = payment.toBuilder()
                .events(new ArrayList<>(payment.getEvents()))
                .orphanCharges(new ArrayList<>(payment.getOrphanCharges()))
                .creationClaimToken(request.token())
                .creationClaimUntil(request.leaseUntil())
                .updatedAt(request.now())
                .creationAttempts(payment.getCreationAttempts() + 1)
                .revision(payment.getRevision() + 1);
        if (first) {
            builder.firstCreationAttemptAt(request.now());
        }
        Payment claimed = builder.build();
        store.put(paymentId, claimed);
        return Optional.of(copy(claimed));
    }

    @Override
    public synchronized Optional<Payment> complete(String paymentId, String claimToken, ProviderCharge charge,
                                                   Instant readyAt, Instant expiresAt, Instant now) {
        Payment payment = store.get(paymentId);
        if (payment == null || !payment.isReservationUnresolved() || claimToken == null
                || !claimToken.equals(payment.getCreationClaimToken())) {
            return Optional.empty();
        }
        return Optional.of(conclude(payment, charge, readyAt, expiresAt, now));
    }

    @Override
    public synchronized void releaseClaim(String paymentId, String claimToken, Instant now) {
        Payment payment = store.get(paymentId);
        if (payment == null || !payment.isReservationUnresolved() || claimToken == null
                || !claimToken.equals(payment.getCreationClaimToken())) {
            return;
        }
        store.put(paymentId, payment.toBuilder()
                .events(new ArrayList<>(payment.getEvents()))
                .orphanCharges(new ArrayList<>(payment.getOrphanCharges()))
                .creationClaimToken(null).creationClaimUntil(null)
                .updatedAt(now).revision(payment.getRevision() + 1).build());
    }

    @Override
    public synchronized Optional<Payment> completeByEvidence(String paymentId, ProviderCharge charge, Instant now) {
        Payment payment = store.get(paymentId);
        if (payment == null || !payment.isReservationUnresolved()) {
            return Optional.empty();
        }
        Payment concluded = conclude(payment, charge, now, now, now);
        if (payment.getCreationClaimToken() != null) {
            Payment flagged = store.get(payment.getPaymentId()).toBuilder()
                    .events(new ArrayList<>(concluded.getEvents()))
                    .orphanCharges(new ArrayList<>(concluded.getOrphanCharges()))
                    .executionUnaccounted(true).build();
            store.put(payment.getPaymentId(), flagged);
            return Optional.of(copy(flagged));
        }
        return Optional.of(concluded);
    }

    @Override
    public synchronized Payment mutate(String paymentId, Consumer<Payment> mutation) {
        Payment payment = store.get(paymentId);
        if (payment == null) {
            throw new PaymentNotFoundException(paymentId);
        }
        Payment working = copy(payment);
        mutation.accept(working);
        store.put(paymentId, working);
        return copy(working);
    }

    private Payment conclude(Payment payment, ProviderCharge charge, Instant readyAt, Instant expiresAt, Instant now) {
        Payment concluded = payment.toBuilder()
                .events(new ArrayList<>(payment.getEvents()))
                .orphanCharges(new ArrayList<>(payment.getOrphanCharges()))
                .status(PaymentStatus.PENDING)
                .providerTransactionId(charge.providerTransactionId())
                .qrCode(charge.qrCode())
                .copyPaste(charge.copyPaste())
                .checkoutUrl(charge.checkoutUrl())
                .readyAt(readyAt).expiresAt(expiresAt).updatedAt(now)
                .creationClaimToken(null).creationClaimUntil(null)
                .revision(payment.getRevision() + 1)
                .build();
        store.put(payment.getPaymentId(), concluded);
        return copy(concluded);
    }

    private static Payment copy(Payment payment) {
        return payment.toBuilder()
                .events(new ArrayList<>(payment.getEvents()))
                .orphanCharges(new ArrayList<>(payment.getOrphanCharges()))
                .build();
    }
}
