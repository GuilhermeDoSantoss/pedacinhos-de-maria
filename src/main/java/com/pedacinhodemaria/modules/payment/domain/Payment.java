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

    /** Endereço do checkout hospedado pelo provedor, quando o pagamento é concluído por redirecionamento. */
    @Field("checkout_url")
    private String checkoutUrl;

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

    /**
     * Instante em que a cobrança ficou pronta para o cliente (QR/copia e cola disponíveis). A janela
     * operacional de 5 minutos conta daqui, e não de createdAt, que é o instante da reserva. Ausente em
     * documentos anteriores à reserva prévia e enquanto a cobrança não está pronta.
     */
    @Field("ready_at")
    private Instant readyAt;

    /** Identifica a execução que detém o direito de chamar o provedor para esta reserva. */
    @Field("creation_claim_token")
    private String creationClaimToken;

    /** Fim da posse acima. Vencida, outra execução PODE reivindicar, se a política de replay permitir. */
    @Field("creation_claim_until")
    private Instant creationClaimUntil;

    /** Quantas vezes uma execução reivindicou esta reserva para chamar o provedor. */
    @Field("creation_attempts")
    @Builder.Default
    private int creationAttempts = 0;

    /** Primeira reivindicação; a janela de replay da chave de idempotência conta daqui. */
    @Field("first_creation_attempt_at")
    private Instant firstCreationAttemptAt;

    /**
     * Cobranças do provedor, ligadas a esta tentativa, que NÃO são a cobrança principal
     * (providerTransactionId): resultado de uma execução superada. Nunca são descartadas por tempo.
     */
    @Field("orphan_charges")
    @Builder.Default
    private List<OrphanCharge> orphanCharges = new ArrayList<>();

    /** Preenchido quando só um humano pode encerrar a situação financeira. Nunca é limpo automaticamente. */
    @Field("intervention_reason")
    private InterventionReason interventionReason;

    /**
     * Verdadeiro quando a reserva saiu de CREATED (adoção ou encerramento manual) enquanto uma execução
     * ainda detinha a posse, isto é, quando uma chamada ao provedor pode estar em andamento ou ter morrido
     * sem registrar o resultado. Fica gravado na MESMA escrita que tirou a reserva de CREATED, então
     * sobrevive a falhas de gravação posteriores e a reinicializações.
     */
    @Field("execution_unaccounted")
    private boolean executionUnaccounted;

    /** Quando, e com qual evidência, uma pessoa revisou a tentativa e liberou o bloqueio por revisão. */
    @Field("human_reviewed_at")
    private Instant humanReviewedAt;

    @Field("human_review_evidence")
    private String humanReviewEvidence;

    /**
     * Versão do documento. Todo escritor (replace de evento, atualização atômica de reserva, mutação de
     * órfãs) a incrementa, e todo replace condicional a confere: é o que impede um replace de apagar
     * campos que outra escrita acabou de gravar. Ausente (0) em documentos antigos.
     */
    @Builder.Default
    private long revision = 0L;

    // ---------- Comportamento de domínio ----------

    /**
     * Cria a reserva: a tentativa nasce CREATED, antes de qualquer chamada ao provedor, com o valor
     * financeiro congelado. paymentId é também a chave de idempotência enviada ao provedor.
     */
    public static Payment reserve(String paymentId, String orderCode, BigDecimal amount, String provider, Instant now) {
        return Payment.builder()
                .paymentId(paymentId)
                .orderCode(orderCode)
                .paymentMethod(PaymentMethod.PIX)
                .amount(amount)
                .status(PaymentStatus.CREATED)
                .provider(provider)
                .createdAt(now)
                .updatedAt(now)
                .build();
    }

    /** Reserva sem cobrança identificada no provedor: o resultado da criação é desconhecido. */
    public boolean isReservationUnresolved() {
        return status == PaymentStatus.CREATED && (providerTransactionId == null || providerTransactionId.isBlank());
    }

    /** Cobranças extras ainda não confirmadas como encerradas pelo provedor (a principal nunca entra). */
    public List<OrphanCharge> pendingOrphans() {
        if (orphanCharges == null) {
            return List.of();
        }
        return orphanCharges.stream()
                .filter(orphan -> !orphan.isSettled())
                .filter(orphan -> !orphan.getProviderTransactionId().equals(providerTransactionId))
                .toList();
    }

    public boolean hasUnresolvedOrphans() {
        return !pendingOrphans().isEmpty();
    }

    /**
     * Revisão humana pendente, derivada só de fatos já gravados: mais de uma execução chamou o provedor para
     * esta tentativa (cada uma pode ter criado uma cobrança que ninguém registrou) ou uma execução ficou sem
     * contabilizar quando a reserva saiu de CREATED. Não depende de nenhuma gravação posterior ter dado certo.
     */
    public boolean needsHumanReview() {
        return (creationAttempts > 1 || executionUnaccounted) && humanReviewedAt == null;
    }

    /**
     * Nenhuma nova tentativa pode ser aberta enquanto houver cobrança extra em aberto, intervenção pendente
     * ou revisão humana pendente.
     */
    public boolean blocksNewAttempt() {
        return interventionReason != null || hasUnresolvedOrphans() || needsHumanReview();
    }

    /**
     * Revisão humana: depois de verificar no provedor todas as cobranças ligadas à referência, uma pessoa
     * libera o bloqueio por revisão e a intervenção. Cobranças extras ainda abertas continuam bloqueando até o
     * provedor confirmar o encerramento delas; nenhum estado do provedor é presumido aqui.
     */
    public void acknowledgeReview(String evidenceReference, Instant now) {
        if (evidenceReference == null || evidenceReference.isBlank()) {
            throw new IllegalArgumentException("A referência da evidência é obrigatória");
        }
        this.humanReviewedAt = now;
        this.humanReviewEvidence = evidenceReference;
        this.interventionReason = null;
        touch(now);
    }

    /**
     * Registra uma cobrança do provedor que não é a principal. Idempotente. Uma cobrança igual à principal
     * não é extra e é ignorada.
     *
     * @return true se a lista mudou
     */
    public boolean addOrphanCandidate(String chargeId, Instant now) {
        if (chargeId == null || chargeId.isBlank() || chargeId.equals(providerTransactionId) || hasOrphan(chargeId)) {
            return false;
        }
        ensureOrphanList().add(OrphanCharge.builder().providerTransactionId(chargeId).detectedAt(now).build());
        touch(now);
        return true;
    }

    /** Guarda o último estado do provedor para a cobrança extra; só uma cobrança já registrada é alterada. */
    public void recordOrphanState(String chargeId, PaymentEventType state, Instant now) {
        List<OrphanCharge> orphans = ensureOrphanList();
        for (int i = 0; i < orphans.size(); i++) {
            OrphanCharge orphan = orphans.get(i);
            if (orphan.getProviderTransactionId().equals(chargeId)) {
                orphans.set(i, orphan.toBuilder().lastKnownState(state).lastCheckedAt(now).build());
                touch(now);
                return;
            }
        }
    }

    /** O primeiro motivo vence: um motivo posterior nunca esconde o original. */
    public void flagIntervention(InterventionReason reason, Instant now) {
        if (interventionReason == null) {
            interventionReason = reason;
            touch(now);
        }
    }

    /**
     * Encerramento manual de uma reserva ambígua, depois que uma pessoa verificou no provedor que nenhuma
     * cobrança existe para esta referência. Não é decisão de tempo nem de ausência de identificador: exige
     * uma referência de evidência e uma reserva que ninguém esteja tentando criar neste momento.
     */
    public void closeAmbiguousReservation(String evidenceReference, Instant now) {
        if (evidenceReference == null || evidenceReference.isBlank()) {
            throw new IllegalArgumentException("A referência da evidência é obrigatória");
        }
        if (!isReservationUnresolved()) {
            throw new IllegalStateException("Só uma reserva sem cobrança identificada pode ser encerrada manualmente");
        }
        if (creationClaimUntil != null && creationClaimUntil.isAfter(now)) {
            throw new IllegalStateException("A reserva ainda está sendo criada junto ao provedor");
        }
        apply(PaymentEvent.builder()
                .providerEventId("manual-closure:" + evidenceReference)
                .type(PaymentEventType.PAYMENT_CANCELLED)
                .occurredAt(now)
                .receivedAt(now)
                .build());
        if (creationClaimToken != null) {
            this.executionUnaccounted = true;
        }
        this.creationClaimToken = null;
        this.creationClaimUntil = null;
    }

    private boolean hasOrphan(String chargeId) {
        return orphanCharges != null
                && orphanCharges.stream().anyMatch(orphan -> orphan.getProviderTransactionId().equals(chargeId));
    }

    private List<OrphanCharge> ensureOrphanList() {
        if (orphanCharges == null) {
            orphanCharges = new ArrayList<>();
        }
        return orphanCharges;
    }

    private void touch(Instant now) {
        this.updatedAt = now;
        this.revision++;
    }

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
        ApplyEventResult result = applyEvent(event);
        if (result != ApplyEventResult.DUPLICATE) {
            this.revision++;
        }
        return result;
    }

    private ApplyEventResult applyEvent(PaymentEvent event) {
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
