package com.pedacinhodemaria.modules.order.service;

import com.mongodb.client.result.UpdateResult;
import com.pedacinhodemaria.modules.order.domain.ReadyNotification;
import com.pedacinhodemaria.modules.order.domain.ReadyNotificationState;
import com.pedacinhodemaria.modules.order.domain.WhatsAppDeliveryStatus;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;

/**
 * Grava o status de entrega em ready_notifications com uma única atualização condicional: o filtro exige o mesmo
 * orderCode (_id) E o mesmo id de mensagem da tentativa atual E rank menor que o do evento (ou nenhum registrado).
 * Nenhum evento atinge outra tentativa do pedido, e nenhuma ordem de chegada faz o status retroceder.
 */
@Component
public class MongoDeliveryStatusStore implements DeliveryStatusStore {

    private final MongoTemplate mongoTemplate;

    public MongoDeliveryStatusStore(MongoTemplate mongoTemplate) {
        this.mongoTemplate = mongoTemplate;
    }

    @Override
    public Result apply(String orderCode, String providerMessageId, WhatsAppDeliveryStatus status, Instant eventAt,
                        String errorCode, Instant now, Duration pendingWindow) {
        for (int attempt = 0; attempt < 2; attempt++) {
            if (tryApply(orderCode, providerMessageId, status, eventAt, errorCode, now)) {
                return Result.APPLIED;
            }
            ReadyNotification existing = mongoTemplate.findById(orderCode, ReadyNotification.class);
            if (existing == null) {
                return Result.UNKNOWN_MESSAGE;
            }
            if (providerMessageId.equals(existing.getProviderMessageId())) {
                if (status.supersedes(existing.getDeliveryRank())) {
                    continue; // o id foi gravado entre a atualização e esta leitura: aplica de novo
                }
                return Result.DUPLICATE_OR_STALE;
            }
            boolean beingRecorded = existing.getProviderMessageId() == null
                    && existing.getState() == ReadyNotificationState.SENDING
                    && existing.getClaimedAt() != null
                    && existing.getClaimedAt().plus(pendingWindow).isAfter(now);
            return beingRecorded ? Result.PENDING_ATTEMPT : Result.UNKNOWN_MESSAGE;
        }
        return Result.PENDING_ATTEMPT; // duas corridas seguidas: deixa a Meta reenviar o evento (o processamento é idempotente)
    }

    private boolean tryApply(String orderCode, String providerMessageId, WhatsAppDeliveryStatus status, Instant eventAt,
                             String errorCode, Instant now) {
        Query query = Query.query(Criteria.where("orderCode").is(orderCode)
                .and("providerMessageId").is(providerMessageId)
                .orOperator(
                        Criteria.where("deliveryRank").exists(false),
                        Criteria.where("deliveryRank").lt(status.rank())));
        Update update = new Update()
                .set("deliveryStatus", status)
                .set("deliveryRank", status.rank())
                .set("deliveryEventAt", eventAt != null ? eventAt : now)
                .set("deliveryUpdatedAt", now);
        if (errorCode != null) {
            update.set("deliveryErrorCode", errorCode);
        } else {
            update.unset("deliveryErrorCode");
        }
        UpdateResult result = mongoTemplate.updateFirst(query, update, ReadyNotification.class);
        return result != null && result.getMatchedCount() == 1;
    }
}
