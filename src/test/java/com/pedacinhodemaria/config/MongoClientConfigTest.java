package com.pedacinhodemaria.config;

import com.mongodb.MongoClientSettings;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MongoClientConfigTest {

    private final MongoClientConfig config = new MongoClientConfig();

    @Test
    void padroesFalhamRapidoECabemNoAtlas() {
        MongoClientSettings.Builder builder = MongoClientSettings.builder();
        config.mongoLimits(Duration.ofSeconds(10), Duration.ofSeconds(10), Duration.ofSeconds(30), 20, Duration.ofMinutes(5))
                .customize(builder);
        MongoClientSettings settings = builder.build();
        assertThat(settings.getClusterSettings().getServerSelectionTimeout(TimeUnit.SECONDS)).isEqualTo(10);
        assertThat(settings.getSocketSettings().getConnectTimeout(TimeUnit.SECONDS)).isEqualTo(10);
        assertThat(settings.getSocketSettings().getReadTimeout(TimeUnit.SECONDS)).isEqualTo(30);
        assertThat(settings.getConnectionPoolSettings().getMaxSize()).isEqualTo(20);
        assertThat(settings.getConnectionPoolSettings().getMaxConnectionIdleTime(TimeUnit.MINUTES)).isEqualTo(5);
    }

    @Test
    void valoresInvalidosImpedemAInicializacao() {
        assertThatThrownBy(() -> config.mongoLimits(Duration.ZERO, Duration.ofSeconds(10), Duration.ofSeconds(30), 20, Duration.ofMinutes(5)))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> config.mongoLimits(Duration.ofSeconds(10), Duration.ofSeconds(10), Duration.ofSeconds(30), 0, Duration.ofMinutes(5)))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> config.mongoLimits(Duration.ofSeconds(10), Duration.ofSeconds(10), Duration.ofSeconds(30), 500, Duration.ofMinutes(5)))
                .isInstanceOf(IllegalStateException.class);
    }
}
