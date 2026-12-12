package com.pedacinhodemaria.modules.payment.repository;

import com.pedacinhodemaria.modules.payment.domain.Payment;

import java.time.Instant;
import java.util.List;

/** Consultas somente leitura que alimentam a recuperação automática, independente do aplicativo do cliente. */
public interface PaymentRecoveryRepository {

    /** Cobranças PENDING já identificadas no provedor, criadas a partir de {@code createdAfter}, mais antigas primeiro. */
    List<Payment> findPendingForRecovery(Instant createdAfter, int limit);

    /** Cobranças PAID sem revisão pendente, alteradas a partir de {@code updatedAfter}: candidatas a curar o pedido. */
    List<Payment> findPaidForOrderHealing(Instant updatedAfter, int limit);
}
