package com.pedacinhodemaria.modules.payment.domain;

import com.pedacinhodemaria.modules.order.domain.PaymentMethod;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.Field;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Representa UMA TENTATIVA de pagamento de um pedido — não um "pagamento do
 * pedido" no sentido permanente. Um mesmo Order pode ter vários documentos
 * Payment ao longo do tempo (uma tentativa falhou, o cliente tentou de
 * novo), mas no máximo UM ativo por vez (ver MongoIndexInitializer, índice
 * order_code_active_unique).
 *
 * Camada: domain. Não conhece Spring, AWS, HTTP ou o PaymentGateway
 * concreto — só os tipos deste pacote e o enum PaymentMethod já existente
 * em order.domain (reaproveitado deliberadamente: é o mesmo vocabulário de
 * "como o cliente está pagando" que o Order já usa para pagamento
 * presencial).
 *
 * Eventos ficam embutidos aqui (events), não em uma collection separada —
 * poucos eventos por tentativa (tipicamente 2 a 4 para PIX), atomicidade
 * de status+evento no mesmo documento, muito abaixo do limite de 16MB do
 * Mongo.
 *
 * Sem campo `active` booleano — atividade é 100% derivada de `status` (ver
 * PaymentStatus.isActive()), evitando uma segunda fonte de verdade a
 * manter sincronizada.
 *
 * qrCode/copyPaste são persistidos aqui, apesar de serem dados "de
 * resposta do gateway" — sem isso, um cliente que recarrega a página
 * perderia o QR Code sem nenhuma forma de recuperá-lo via
 * GetPaymentUseCase. São strings curtas, sem dado sensível.
 */
@Document(collection = "payments")
@Getter
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class Payment {

    @Id
    private String id;

    /**
     * Identidade de negócio do agregado — UUID gerado na criação, usado como
     * referência externa ao provider (idempotency key/txid, quando
     * suportado) e como identificador nas respostas da API. Diferente de
     * `id` (técnico, do Mongo) e de `orderCode` (pertence ao Order).
     */
    @Field("payment_id")
    private String paymentId;

    /**
     * Referência ao Order — mesmo tipo de Order.orderCode (String), nunca o
     * `id` técnico do Mongo do Order. Payment não guarda cópia de nenhum
     * outro dado do Order.
     */
    @Field("order_code")
    private String orderCode;

    private PaymentMethod paymentMethod;

    /** Valor a cobrar — sempre determinado pelo backend a partir do Order, nunca por entrada externa. */
    private BigDecimal amount;

    private PaymentStatus status;

    /** Nome do provider (ex.: "SANDBOX") — string simples, só um provider ativo por vez. */
    private String provider;

    @Field("provider_transaction_id")
    private String providerTransactionId;

    @Field("qr_code")
    private String qrCode;

    @Field("copy_paste")
    private String copyPaste;

    @Builder.Default
    private List<PaymentEvent> events = new ArrayList<>();

    /**
     * true quando o Payment chegou a PAID por um caminho anômalo (ex.: após
     * já estar FAILED/EXPIRED/CANCELLED) — sinaliza revisão humana. Nunca
     * reiniciado automaticamente para false.
     */
    @Field("review_required")
    @Builder.Default
    private boolean reviewRequired = false;

    @Field("expires_at")
    private Instant expiresAt;

    private Instant createdAt;

    private Instant updatedAt;

    // ---------- Comportamento de domínio ----------

    /**
     * Único ponto de mutação de estado do Payment. Nunca chamar
     * setStatus(...) diretamente fora desta classe (não há setter público
     * gerado para status/events — Lombok @Getter não gera setters).
     *
     * IMPORTANTE: este método é PURO em memória — não persiste nada. Quem
     * chama (ProcessPaymentEventUseCase) é responsável por persistir de
     * forma condicional/atômica, para proteger contra concorrência entre
     * duas chamadas simultâneas ao mesmo Payment (ver javadoc de
     * ProcessPaymentEventUseCase).
     *
     * @return o resultado da aplicação — a camada de aplicação decide o que
     *         fazer a seguir com base nele.
     */
    public ApplyEventResult apply(PaymentEvent event) {
        if (hasProcessedEvent(event.getProviderEventId())) {
            return ApplyEventResult.DUPLICATE;
        }

        PaymentStatus targetStatus = resolveTargetStatus(event.getType());

        if (status == PaymentStatus.PAID) {
            // PAID só aceita REFUNDED como próxima transição real; qualquer
            // outro evento chegando depois é fora de ordem — o dinheiro já
            // está confirmado, nada a fazer além de registrar o evento.
            recordEvent(event);
            return ApplyEventResult.IGNORED_OUT_OF_ORDER;
        }

        if (status.isTerminal() && targetStatus == PaymentStatus.PAID) {
            // Situação anômala: confirmação de pagamento para uma tentativa
            // já considerada encerrada (FAILED/EXPIRED/CANCELLED). O
            // dinheiro é um fato externo — não ignoramos, mas marcamos para
            // revisão humana.
            this.status = PaymentStatus.PAID;
            this.reviewRequired = true;
            this.updatedAt = event.getReceivedAt();
            recordEvent(event);
            return ApplyEventResult.ANOMALY;
        }

        if (status.isTerminal()) {
            recordEvent(event);
            return ApplyEventResult.IGNORED_OUT_OF_ORDER;
        }

        if (!status.canTransitionTo(targetStatus)) {
            // Ex.: CREATED recebendo PAID diretamente (pulando PENDING) —
            // plausível se o provider confirmar antes de processarmos o
            // evento de aceitação. Tratado como transição direta válida,
            // não como erro.
            if (targetStatus == PaymentStatus.PAID) {
                this.status = PaymentStatus.PAID;
                this.updatedAt = event.getReceivedAt();
                recordEvent(event);
                return ApplyEventResult.APPLIED;
            }
            recordEvent(event);
            return ApplyEventResult.IGNORED_OUT_OF_ORDER;
        }

        this.status = targetStatus;
        this.updatedAt = event.getReceivedAt();
        recordEvent(event);
        return ApplyEventResult.APPLIED;
    }

    private PaymentStatus resolveTargetStatus(PaymentEventType type) {
        return switch (type) {
            case PROVIDER_ACCEPTED -> PaymentStatus.PENDING;
            case PAYMENT_APPROVED -> PaymentStatus.PAID;
            case PAYMENT_FAILED -> PaymentStatus.FAILED;
            case PAYMENT_EXPIRED -> PaymentStatus.EXPIRED;
            case PAYMENT_CANCELLED -> PaymentStatus.CANCELLED;
        };
    }

    private boolean hasProcessedEvent(String providerEventId) {
        return events.stream().anyMatch(e -> e.getProviderEventId().equals(providerEventId));
    }

    private void recordEvent(PaymentEvent event) {
        events.add(event);
    }

    public boolean isActive() {
        return status.isActive();
    }
    /**
 * Verifica se o prazo operacional do PIX terminou.
 * Não altera o status financeiro nem registra eventos.
 */
    public boolean isPastDeadline(Instant now) {
        return expiresAt != null && !now.isBefore(expiresAt);
    }
}
