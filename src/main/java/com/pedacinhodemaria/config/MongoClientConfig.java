package com.pedacinhodemaria.config;

import com.mongodb.MongoClientSettings;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.mongo.MongoClientSettingsBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * Limites explícitos do cliente MongoDB (Atlas). Sem eles, o driver espera até 30 s para escolher um servidor: com o
 * Atlas fora do ar, cada requisição prenderia uma thread do Tomcat por 30 s, e o health check só acusaria a falha
 * depois disso. Com estes padrões a falha aparece em ~10 s e o pool cabe no limite de conexões dos planos menores
 * do Atlas. Todos os valores podem ser ajustados por variável de ambiente (APP_MONGO_*).
 */
@Configuration
@Slf4j
public class MongoClientConfig {

    @Bean
    public MongoClientSettingsBuilderCustomizer mongoLimits(
            @Value("${app.mongo.server-selection-timeout:PT10S}") Duration serverSelectionTimeout,
            @Value("${app.mongo.connect-timeout:PT10S}") Duration connectTimeout,
            @Value("${app.mongo.read-timeout:PT30S}") Duration readTimeout,
            @Value("${app.mongo.max-pool-size:20}") int maxPoolSize,
            @Value("${app.mongo.max-connection-idle-time:PT5M}") Duration maxIdle) {
        requirePositive("app.mongo.server-selection-timeout", serverSelectionTimeout);
        requirePositive("app.mongo.connect-timeout", connectTimeout);
        requirePositive("app.mongo.read-timeout", readTimeout);
        requirePositive("app.mongo.max-connection-idle-time", maxIdle);
        if (maxPoolSize < 1 || maxPoolSize > 200) {
            throw new IllegalStateException("app.mongo.max-pool-size deve estar entre 1 e 200");
        }
        log.info("MONGO_CLIENT_LIMITS serverSelection={} connect={} read={} maxPool={} maxIdle={}",
                serverSelectionTimeout, connectTimeout, readTimeout, maxPoolSize, maxIdle);
        return builder -> apply(builder, serverSelectionTimeout, connectTimeout, readTimeout, maxPoolSize, maxIdle);
    }

    static MongoClientSettings.Builder apply(MongoClientSettings.Builder builder, Duration serverSelectionTimeout,
                                             Duration connectTimeout, Duration readTimeout, int maxPoolSize, Duration maxIdle) {
        return builder
                .applyToClusterSettings(c -> c.serverSelectionTimeout(serverSelectionTimeout.toMillis(), TimeUnit.MILLISECONDS))
                .applyToSocketSettings(s -> s.connectTimeout((int) connectTimeout.toMillis(), TimeUnit.MILLISECONDS)
                        .readTimeout((int) readTimeout.toMillis(), TimeUnit.MILLISECONDS))
                .applyToConnectionPoolSettings(p -> p.maxSize(maxPoolSize)
                        .maxConnectionIdleTime(maxIdle.toMillis(), TimeUnit.MILLISECONDS));
    }

    private static void requirePositive(String name, Duration value) {
        if (value == null || value.isZero() || value.isNegative()) {
            throw new IllegalStateException(name + " deve ser positivo");
        }
    }
}
