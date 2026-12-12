package com.pedacinhodemaria.modules.payment.repository;

import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.domain.PaymentStatus;
import com.pedacinhodemaria.modules.payment.domain.ProviderCharge;
import com.pedacinhodemaria.shared.exception.PaymentConcurrencyException;
import com.pedacinhodemaria.shared.exception.PaymentNotFoundException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Implementação MongoDB da reserva de pagamento.
 *
 * Posse, conclusão, liberação e adoção são findAndModify com a condição de estado na própria consulta:
 * o MongoDB avalia condição e escrita atomicamente sobre o mesmo documento, então dois chamadores nunca
 * vencem a mesma disputa. Mutações compostas (cobranças extras, intervenção, encerramento manual) usam
 * replace condicional à revisão, o mesmo mecanismo de ProcessPaymentEventUseCase.
 *
 * Os nomes em Criteria/Update são os das propriedades Java; o mapeamento os traduz para os nomes de campo
 * (payment_id, provider_transaction_id...).
 */
@Repository
@RequiredArgsConstructor
@Slf4j
public class MongoPaymentReservationRepository implements PaymentReservationRepository {

    private static final int MAX_MUTATION_ATTEMPTS = 5;

    private final MongoTemplate mongoTemplate;

    @Override
    public ReservationResult reserve(Payment reservation) {
        try {
            return new ReservationResult(mongoTemplate.insert(reservation), true);
        } catch (DuplicateKeyException ex) {
            // Colisão do próprio paymentId nunca é engolida. A decisão é por estado gravado, nunca pelo texto da
            // mensagem do driver: se o paymentId já existe, a duplicidade é dele; senão é a tentativa ativa do pedido.
            if (findByPaymentId(reservation.getPaymentId()).isPresent()) {
                throw ex;
            }
            Payment active = findActiveByOrderCode(reservation.getOrderCode()).orElseThrow(() -> ex);
            log.info("PAYMENT_RESERVATION_ALREADY_ACTIVE orderCode={} paymentId={}",
                    reservation.getOrderCode(), active.getPaymentId());
            return new ReservationResult(active, false);
        }
    }

    @Override
    public Optional<Payment> findByPaymentId(String paymentId) {
        return Optional.ofNullable(mongoTemplate.findOne(byPaymentId(paymentId), Payment.class));
    }

    @Override
    public Optional<Payment> tryClaim(String paymentId, ClaimRequest request) {
        Optional<Payment> first = claim(paymentId, request, firstAttemptCriteria(), true);
        if (first.isPresent() || request.replayNotBefore() == null) {
            return first;
        }
        return claim(paymentId, request, replayAttemptCriteria(request.replayNotBefore()), false);
    }

    @Override
    public Optional<Payment> complete(String paymentId, String claimToken, ProviderCharge charge, Instant readyAt,
                                      Instant expiresAt, Instant now) {
        Query query = Query.query(Criteria.where("paymentId").is(paymentId)
                .and("status").is(PaymentStatus.CREATED)
                .and("providerTransactionId").is(null)
                .and("creationClaimToken").is(claimToken));
        Update update = concludeUpdate(charge, readyAt, expiresAt, now);
        return Optional.ofNullable(modify(query, update));
    }

    @Override
    public void releaseClaim(String paymentId, String claimToken, Instant now) {
        Query query = Query.query(Criteria.where("paymentId").is(paymentId)
                .and("status").is(PaymentStatus.CREATED)
                .and("providerTransactionId").is(null)
                .and("creationClaimToken").is(claimToken));
        Update update = new Update()
                .unset("creationClaimToken")
                .unset("creationClaimUntil")
                .set("updatedAt", now)
                .inc("revision", 1L);
        modify(query, update);
    }

    @Override
    public Optional<Payment> completeByEvidence(String paymentId, ProviderCharge charge, Instant now) {
        // Com uma posse ainda registrada, uma execução pode estar em andamento ou ter morrido sem registrar o
        // resultado: a MESMA escrita que tira a reserva de CREATED grava executionUnaccounted.
        for (int round = 1; round <= 2; round++) {
            Query withClaim = Query.query(Criteria.where("paymentId").is(paymentId)
                    .and("status").is(PaymentStatus.CREATED)
                    .and("providerTransactionId").is(null)
                    .and("creationClaimToken").ne(null));
            Payment flagged = modify(withClaim, concludeUpdate(charge, now, now, now).set("executionUnaccounted", true));
            if (flagged != null) {
                return Optional.of(flagged);
            }
            Query withoutClaim = Query.query(Criteria.where("paymentId").is(paymentId)
                    .and("status").is(PaymentStatus.CREATED)
                    .and("providerTransactionId").is(null)
                    .and("creationClaimToken").is(null));
            Payment plain = modify(withoutClaim, concludeUpdate(charge, now, now, now));
            if (plain != null) {
                return Optional.of(plain);
            }
            // nenhuma das duas casou: ou a reserva já não está CREATED, ou uma posse foi tomada/liberada entre
            // as duas leituras; a segunda rodada resolve o segundo caso e o primeiro termina vazio.
        }
        return Optional.empty();
    }

    @Override
    public Payment mutate(String paymentId, Consumer<Payment> mutation) {
        for (int attempt = 1; attempt <= MAX_MUTATION_ATTEMPTS; attempt++) {
            Payment current = mongoTemplate.findOne(byPaymentId(paymentId), Payment.class);
            if (current == null) {
                throw new PaymentNotFoundException(paymentId);
            }
            long revisionBefore = current.getRevision();
            mutation.accept(current);

            Query guarded = Query.query(new Criteria().andOperator(
                    Criteria.where("paymentId").is(paymentId),
                    PaymentVersionGuard.revisionIs(revisionBefore)));
            if (mongoTemplate.findAndReplace(guarded, current) != null) {
                return current;
            }
            log.debug("Corrida ao alterar o pagamento {} — tentativa {}/{}", paymentId, attempt, MAX_MUTATION_ATTEMPTS);
        }
        throw new PaymentConcurrencyException(paymentId);
    }

    private Optional<Payment> findActiveByOrderCode(String orderCode) {
        Query query = Query.query(Criteria.where("orderCode").is(orderCode)
                .and("status").in(PaymentStatus.activeStates()));
        return Optional.ofNullable(mongoTemplate.findOne(query, Payment.class));
    }

    private Optional<Payment> claim(String paymentId, ClaimRequest request, Criteria attemptCriteria,
                                    boolean firstAttempt) {
        Criteria leaseFree = new Criteria().orOperator(
                Criteria.where("creationClaimUntil").is(null),
                Criteria.where("creationClaimUntil").lte(request.now()));
        Criteria reservable = Criteria.where("paymentId").is(paymentId)
                .and("status").is(PaymentStatus.CREATED)
                .and("providerTransactionId").is(null);
        Query query = Query.query(new Criteria().andOperator(reservable, leaseFree, attemptCriteria));

        Update update = new Update()
                .set("creationClaimToken", request.token())
                .set("creationClaimUntil", request.leaseUntil())
                .set("updatedAt", request.now())
                .inc("creationAttempts", 1)
                .inc("revision", 1L);
        if (firstAttempt) {
            update.set("firstCreationAttemptAt", request.now());
        }
        return Optional.ofNullable(modify(query, update));
    }

    private Criteria firstAttemptCriteria() {
        return Criteria.where("creationAttempts").in(0, null);
    }

    private Criteria replayAttemptCriteria(Instant replayNotBefore) {
        return Criteria.where("creationAttempts").gte(1)
                .and("firstCreationAttemptAt").gte(replayNotBefore);
    }

    private Update concludeUpdate(ProviderCharge charge, Instant readyAt, Instant expiresAt, Instant now) {
        return new Update()
                .set("status", PaymentStatus.PENDING)
                .set("providerTransactionId", charge.providerTransactionId())
                .set("qrCode", charge.qrCode())
                .set("copyPaste", charge.copyPaste())
                .set("checkoutUrl", charge.checkoutUrl())
                .set("readyAt", readyAt)
                .set("expiresAt", expiresAt)
                .set("updatedAt", now)
                .unset("creationClaimToken")
                .unset("creationClaimUntil")
                .inc("revision", 1L);
    }

    private Payment modify(Query query, Update update) {
        return mongoTemplate.findAndModify(query, update, FindAndModifyOptions.options().returnNew(true), Payment.class);
    }

    private Query byPaymentId(String paymentId) {
        return Query.query(Criteria.where("paymentId").is(paymentId));
    }
}
