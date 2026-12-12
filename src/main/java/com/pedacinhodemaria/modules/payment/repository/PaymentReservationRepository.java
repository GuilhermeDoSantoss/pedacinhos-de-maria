package com.pedacinhodemaria.modules.payment.repository;

import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.domain.ProviderCharge;

import java.time.Instant;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Porta de persistência da reserva de pagamento: toda operação que decide quem pode chamar o provedor e
 * quem pode concluir a reserva é atômica no armazenamento, nunca "ler, decidir, gravar" em memória.
 *
 * A posse (claim) e a conclusão são fenceadas por um token: uma execução antiga, que perdeu a posse, nunca
 * consegue concluir nem sobrescrever o que outra execução gravou.
 */
public interface PaymentReservationRepository {

    /** @param payment a reserva; created=false quando já existia tentativa ativa e ela foi devolvida */
    record ReservationResult(Payment payment, boolean created) {
    }

    /**
     * @param token          identifica a execução que reivindica
     * @param now            instante da reivindicação
     * @param leaseUntil     fim da posse
     * @param replayNotBefore se não nulo, permite reivindicar uma reserva já tentada, desde que a primeira
     *                       tentativa tenha sido neste instante ou depois; nulo desliga qualquer replay
     */
    record ClaimRequest(String token, Instant now, Instant leaseUntil, Instant replayNotBefore) {
    }

    /**
     * Insere a reserva. O índice único parcial por pedido garante uma tentativa ativa: se já houver uma,
     * ela é devolvida em vez de uma nova.
     */
    ReservationResult reserve(Payment reservation);

    Optional<Payment> findByPaymentId(String paymentId);

    /**
     * Reivindica, de forma atômica, o direito de chamar o provedor para a reserva. Só uma execução vence.
     * A primeira reivindicação é sempre permitida; as seguintes só se request.replayNotBefore permitir. Uma
     * reserva com posse ainda vigente, já concluída ou encerrada nunca é reivindicada.
     */
    Optional<Payment> tryClaim(String paymentId, ClaimRequest request);

    /**
     * Conclui a reserva (CREATED → PENDING) se, e somente se, ela ainda for CREATED, sem cobrança
     * identificada e com a posse deste token. Vazio significa que a execução foi superada.
     */
    Optional<Payment> complete(String paymentId, String claimToken, ProviderCharge charge, Instant readyAt,
                               Instant expiresAt, Instant now);

    /** Libera a posse deste token, sem alterar mais nada. */
    void releaseClaim(String paymentId, String claimToken, Instant now);

    /**
     * Conclui uma reserva por evidência verificada do provedor (adoção). A cobrança nasce com prazo já
     * vencido, para ser encerrada pela reconciliação e nunca entregue ao cliente. Vazio se a reserva já
     * não é CREATED sem cobrança.
     */
    Optional<Payment> completeByEvidence(String paymentId, ProviderCharge charge, Instant now);

    /**
     * Aplica uma mutação de domínio à versão atual do documento e a grava só se ninguém o alterou nesse
     * meio tempo; senão relê e repete. Esgotadas as tentativas, lança PaymentConcurrencyException.
     */
    Payment mutate(String paymentId, Consumer<Payment> mutation);
}
