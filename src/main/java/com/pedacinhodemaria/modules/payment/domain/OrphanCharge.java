package com.pedacinhodemaria.modules.payment.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.springframework.data.mongodb.core.mapping.Field;

import java.time.Instant;

/**
 * Cobrança do provedor ligada a uma tentativa de pagamento sem ser a cobrança principal dela: o resultado
 * de uma execução de criação que perdeu a posse da reserva depois de já ter chamado o provedor.
 *
 * Existe porque cancelar não neutraliza: a cobrança extra pode continuar pagável. Por isso ela é registrada
 * ANTES de qualquer tentativa de cancelamento e só deixa de bloquear nova cobrança quando o provedor
 * confirma um estado final não aprovado (ver {@link #isSettled()}).
 */
@Getter
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class OrphanCharge {

    @Field("provider_transaction_id")
    private String providerTransactionId;

    @Field("detected_at")
    private Instant detectedAt;

    /** Último estado confirmado pelo provedor; null enquanto nunca foi confirmado. */
    @Field("last_known_state")
    private PaymentEventType lastKnownState;

    @Field("last_checked_at")
    private Instant lastCheckedAt;

    /** Só um estado final NÃO aprovado encerra a cobrança extra. Aprovada, ela é dinheiro recebido em duplicidade. */
    public boolean isSettled() {
        return lastKnownState == PaymentEventType.PAYMENT_FAILED
                || lastKnownState == PaymentEventType.PAYMENT_EXPIRED
                || lastKnownState == PaymentEventType.PAYMENT_CANCELLED;
    }
}
