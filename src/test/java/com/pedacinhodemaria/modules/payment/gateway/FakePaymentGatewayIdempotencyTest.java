package com.pedacinhodemaria.modules.payment.gateway;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.ArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FakePaymentGatewayIdempotencyTest {

    private final FakePaymentGateway gateway = new FakePaymentGateway();

    @Test
    void repeatingTheSameKeyAndAmountReturnsTheSameCharge() {
        PaymentGatewayResponse first = gateway.createPayment(new PaymentGatewayRequest("p1", new BigDecimal("30.90")));
        PaymentGatewayResponse second = gateway.createPayment(new PaymentGatewayRequest("p1", new BigDecimal("30.90")));

        assertThat(second).isEqualTo(first);
        assertThat(gateway.fetchPayment(first.providerTransactionId()).externalReference()).isEqualTo("p1");
    }

    @Test
    void theSameKeyWithAnotherAmountIsAConflictAndCreatesNothing() {
        PaymentGatewayResponse first = gateway.createPayment(new PaymentGatewayRequest("p1", new BigDecimal("30.90")));

        assertThatThrownBy(() -> gateway.createPayment(new PaymentGatewayRequest("p1", new BigDecimal("31.00"))))
                .isInstanceOf(PaymentGatewayConflictException.class);

        assertThat(gateway.fetchPayment(first.providerTransactionId()).amount()).isEqualByComparingTo("30.90");
    }

    @Test
    void anAmountWithAnotherScaleIsTheSameAmount() {
        PaymentGatewayResponse first = gateway.createPayment(new PaymentGatewayRequest("p1", new BigDecimal("30.9")));
        PaymentGatewayResponse second = gateway.createPayment(new PaymentGatewayRequest("p1", new BigDecimal("30.90")));

        assertThat(second.providerTransactionId()).isEqualTo(first.providerTransactionId());
    }

    @Test
    void differentKeysCreateDifferentCharges() {
        PaymentGatewayResponse first = gateway.createPayment(new PaymentGatewayRequest("p1", new BigDecimal("30.90")));
        PaymentGatewayResponse second = gateway.createPayment(new PaymentGatewayRequest("p2", new BigDecimal("30.90")));

        assertThat(second.providerTransactionId()).isNotEqualTo(first.providerTransactionId());
    }

    @Test
    void concurrentRepetitionsOfTheSameKeyYieldASingleCharge() throws Exception {
        int threads = 16;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<String>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            Callable<String> task = () -> {
                start.await();
                return gateway.createPayment(new PaymentGatewayRequest("p1", new BigDecimal("30.90"))).providerTransactionId();
            };
            futures.add(pool.submit(task));
        }
        start.countDown();
        Set<String> ids = futures.stream().map(future -> {
            try {
                return future.get(10, TimeUnit.SECONDS);
            } catch (Exception ex) {
                throw new IllegalStateException(ex);
            }
        }).collect(Collectors.toSet());
        pool.shutdownNow();

        assertThat(ids).hasSize(1);
    }
}
