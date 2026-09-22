package com.pedacinhodemaria.modules.payment.repository;

import com.pedacinhodemaria.modules.payment.domain.Payment;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.List;
import java.util.Optional;

public interface PaymentRepository extends MongoRepository<Payment, String> {

    Optional<Payment> findByPaymentId(String paymentId);

    List<Payment> findByOrderCodeOrderByCreatedAtDesc(String orderCode);

    Optional<Payment> findByProviderAndProviderTransactionId(String provider, String providerTransactionId);
}
