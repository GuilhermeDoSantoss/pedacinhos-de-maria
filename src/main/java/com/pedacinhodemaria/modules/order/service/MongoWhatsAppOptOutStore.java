package com.pedacinhodemaria.modules.order.service;

import com.pedacinhodemaria.modules.order.domain.WhatsAppOptOutSource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;

import java.time.Instant;

/**
 * Coleção whatsapp_opt_outs, um documento por número (_id = chave de WhatsAppPhoneKey). Fica fora de orders e de
 * ready_notifications de propósito: vale para o número e precisa continuar existindo depois que os pedidos e os
 * registros de envio expiram. O _id já é único, então não exige índice extra e o upsert é atômico.
 * Guarda só a chave, o instante, a origem e quem registrou; nenhum nome nem texto de mensagem.
 */
@Component
public class MongoWhatsAppOptOutStore implements WhatsAppOptOutStore {

    static final String COLLECTION = "whatsapp_opt_outs";

    private final MongoTemplate mongoTemplate;

    public MongoWhatsAppOptOutStore(MongoTemplate mongoTemplate) {
        this.mongoTemplate = mongoTemplate;
    }

    @Override
    public boolean isOptedOut(String phoneKey) {
        return mongoTemplate.exists(Query.query(Criteria.where("_id").is(phoneKey)), COLLECTION);
    }

    @Override
    public void optOut(String phoneKey, Instant at, WhatsAppOptOutSource source, String recordedBy, String orderCode) {
        Update update = new Update()
                .setOnInsert("revokedAt", at)
                .setOnInsert("source", source.name());
        if (recordedBy != null) {
            update.setOnInsert("recordedBy", recordedBy);
        }
        if (orderCode != null) {
            update.setOnInsert("orderCode", orderCode);
        }
        try {
            mongoTemplate.upsert(Query.query(Criteria.where("_id").is(phoneKey)), update, COLLECTION);
        } catch (DuplicateKeyException ex) {
            // outra revogação do mesmo número gravou no mesmo instante: o resultado desejado já existe
        }
    }
}
