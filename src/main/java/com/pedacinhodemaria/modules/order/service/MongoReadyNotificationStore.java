package com.pedacinhodemaria.modules.order.service;

import com.mongodb.client.result.UpdateResult;
import com.pedacinhodemaria.modules.order.domain.ReadyNotification;
import com.pedacinhodemaria.modules.order.domain.ReadyNotificationState;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * Implementação em MongoDB. A reserva é um upsert condicional sobre o _id (orderCode):
 * - sem registro, o upsert cria o registro e só uma chamada simultânea vence;
 * - com registro que não atende à condição, o upsert tenta criar um _id repetido e o banco responde
 *   com chave duplicada, que significa "reserva não obtida".
 * Nenhuma dessas operações toca na coleção de pedidos.
 */
@Component
public class MongoReadyNotificationStore implements ReadyNotificationStore {

    private final MongoTemplate mongoTemplate;

    public MongoReadyNotificationStore(MongoTemplate mongoTemplate) {
        this.mongoTemplate = mongoTemplate;
    }

    @Override
    public Optional<ReadyNotification> find(String orderCode) {
        return Optional.ofNullable(mongoTemplate.findById(orderCode, ReadyNotification.class));
    }

    @Override
    public boolean claim(String orderCode, String claimId, Instant now, Duration lease,
                         boolean resendConfirmed, String confirmedBy) {
        Criteria byCode = Criteria.where("orderCode").is(orderCode);
        Query query = Query.query(resendConfirmed
                ? byCode.orOperator(
                        Criteria.where("state").in(ReadyNotificationState.REJECTED, ReadyNotificationState.ACCEPTED,
                                ReadyNotificationState.UNKNOWN),
                        Criteria.where("state").is(ReadyNotificationState.SENDING).and("claimedAt").lt(now.minus(lease)))
                : byCode.and("state").is(ReadyNotificationState.REJECTED));

        Update update = new Update()
                .set("state", ReadyNotificationState.SENDING)
                .set("claimId", claimId)
                .set("claimedAt", now)
                .unset("finishedAt")
                .unset("providerMessageId")
                .unset("failureCode")
                .unset("deliveryStatus")
                .unset("deliveryRank")
                .unset("deliveryEventAt")
                .unset("deliveryUpdatedAt")
                .unset("deliveryErrorCode")
                .inc("attempts", 1);
        if (resendConfirmed) {
            update.set("resendConfirmedBy", confirmedBy).set("resendConfirmedAt", now);
        }

        try {
            ReadyNotification claimed = mongoTemplate.findAndModify(query, update,
                    FindAndModifyOptions.options().upsert(true).returnNew(true), ReadyNotification.class);
            return claimed != null && claimId.equals(claimed.getClaimId());
        } catch (DuplicateKeyException ex) {
            return false;
        }
    }

    @Override
    public boolean finish(String orderCode, String claimId, ReadyNotificationState state,
                          String providerMessageId, String failureCode, Instant now) {
        Query query = Query.query(Criteria.where("orderCode").is(orderCode)
                .and("claimId").is(claimId)
                .and("state").is(ReadyNotificationState.SENDING));
        Update update = new Update().set("state", state).set("finishedAt", now);
        if (providerMessageId != null) {
            update.set("providerMessageId", providerMessageId);
        }
        if (failureCode != null) {
            update.set("failureCode", failureCode);
        }
        UpdateResult result = mongoTemplate.updateFirst(query, update, ReadyNotification.class);
        return result != null && result.getMatchedCount() == 1;
    }
}
