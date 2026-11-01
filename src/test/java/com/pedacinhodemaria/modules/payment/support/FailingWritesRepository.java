package com.pedacinhodemaria.modules.payment.support;

import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.domain.ProviderCharge;
import com.pedacinhodemaria.modules.payment.repository.PaymentReservationRepository;

import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Decorador de teste que faz as GRAVAÇÕES compostas (mutate) falharem como um banco indisponível faria: nenhuma
 * alteração chega ao armazenamento delegado quando a falha dispara. Leituras e as operações atômicas de posse e
 * conclusão não são afetadas, para isolar a falha de gravação de cobranças extras.
 */
public class FailingWritesRepository implements PaymentReservationRepository {

    private final PaymentReservationRepository delegate;
    private final AtomicInteger mutateCalls = new AtomicInteger();
    private volatile int failFirst;
    private volatile int allowFirst = Integer.MAX_VALUE;

    public FailingWritesRepository(PaymentReservationRepository delegate) {
        this.delegate = delegate;
    }

    /** As próximas {@code count} gravações falham; depois voltam ao normal. */
    public void failNextMutations(int count) {
        this.failFirst = count;
    }

    /** Toda gravação falha, sem fim. */
    public void failAllMutations() {
        this.allowFirst = 0;
    }

    /** As primeiras {@code count} gravações passam; todas as seguintes falham. */
    public void failAfter(int count) {
        this.allowFirst = count;
    }

    public int mutateCalls() {
        return mutateCalls.get();
    }

    @Override
    public Payment mutate(String paymentId, Consumer<Payment> mutation) {
        int call = mutateCalls.incrementAndGet();
        if (call <= failFirst || call > allowFirst) {
            throw new IllegalStateException("falha de gravação simulada");
        }
        return delegate.mutate(paymentId, mutation);
    }

    @Override
    public ReservationResult reserve(Payment reservation) {
        return delegate.reserve(reservation);
    }

    @Override
    public Optional<Payment> findByPaymentId(String paymentId) {
        return delegate.findByPaymentId(paymentId);
    }

    @Override
    public Optional<Payment> tryClaim(String paymentId, ClaimRequest request) {
        return delegate.tryClaim(paymentId, request);
    }

    @Override
    public Optional<Payment> complete(String paymentId, String claimToken, ProviderCharge charge, Instant readyAt,
                                      Instant expiresAt, Instant now) {
        return delegate.complete(paymentId, claimToken, charge, readyAt, expiresAt, now);
    }

    @Override
    public void releaseClaim(String paymentId, String claimToken, Instant now) {
        delegate.releaseClaim(paymentId, claimToken, now);
    }

    @Override
    public Optional<Payment> completeByEvidence(String paymentId, ProviderCharge charge, Instant now) {
        return delegate.completeByEvidence(paymentId, charge, now);
    }
}
