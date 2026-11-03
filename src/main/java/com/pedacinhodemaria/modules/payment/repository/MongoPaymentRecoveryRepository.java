package com.pedacinhodemaria.modules.payment.repository;

import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.domain.PaymentStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;

@Repository
@RequiredArgsConstructor
public class MongoPaymentRecoveryRepository implements PaymentRecoveryRepository {

    private final MongoTemplate mongoTemplate;

    @Override
    public List<Payment> findPendingForRecovery(Instant createdAfter, int limit) {
        Query query = Query.query(Criteria.where("status").is(PaymentStatus.PENDING)
                        .and("providerTransactionId").ne(null)
                        .and("createdAt").gte(createdAfter))
                .with(Sort.by(Sort.Direction.ASC, "createdAt"))
                .limit(limit);
        return mongoTemplate.find(query, Payment.class);
    }

    @Override
    public List<Payment> findPaidForOrderHealing(Instant updatedAfter, int limit) {
        Query query = Query.query(Criteria.where("status").is(PaymentStatus.PAID)
                        .and("reviewRequired").is(false)
                        .and("updatedAt").gte(updatedAfter))
                .with(Sort.by(Sort.Direction.ASC, "updatedAt"))
                .limit(limit);
        return mongoTemplate.find(query, Payment.class);
    }
}
