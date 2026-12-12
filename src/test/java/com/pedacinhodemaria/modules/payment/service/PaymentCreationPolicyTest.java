package com.pedacinhodemaria.modules.payment.service;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PaymentCreationPolicyTest {

    private static final Instant NOW = Instant.parse("2026-10-31T12:00:00Z");

    @Test
    void replayIsOffWhenTheWindowIsZeroWhichIsTheDefault() {
        PaymentCreationPolicy policy = new PaymentCreationPolicy(Duration.ofSeconds(45), Duration.ZERO);

        assertThat(policy.replayEnabled()).isFalse();
        assertThat(policy.replayNotBefore(NOW)).isNull();
    }

    @Test
    void anEnabledWindowLooksBackFromNow() {
        PaymentCreationPolicy policy = new PaymentCreationPolicy(Duration.ofSeconds(45), Duration.ofSeconds(90));

        assertThat(policy.replayEnabled()).isTrue();
        assertThat(policy.replayNotBefore(NOW)).isEqualTo(NOW.minusSeconds(90));
        assertThat(policy.lease()).isEqualTo(Duration.ofSeconds(45));
    }

    @Test
    void aLeaseShorterThanTheWorstCaseOfTheHttpCallIsRefusedAtStartup() {
        assertThatThrownBy(() -> new PaymentCreationPolicy(Duration.ofSeconds(19), Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PaymentCreationPolicy(null, Duration.ZERO)).isInstanceOf(IllegalArgumentException.class);
        assertThat(new PaymentCreationPolicy(Duration.ofSeconds(20), Duration.ZERO).lease()).isEqualTo(Duration.ofSeconds(20));
    }

    @Test
    void aNegativeReplayWindowIsRefused() {
        assertThatThrownBy(() -> new PaymentCreationPolicy(Duration.ofSeconds(45), Duration.ofSeconds(-1)))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
