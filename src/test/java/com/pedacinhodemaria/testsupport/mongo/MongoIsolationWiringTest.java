package com.pedacinhodemaria.testsupport.mongo;

import com.mongodb.MongoClientSettings;
import com.mongodb.ServerAddress;
import com.mongodb.client.MongoClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.mongo.MongoAutoConfiguration;
import org.springframework.boot.autoconfigure.mongo.MongoClientSettingsBuilderCustomizer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Prova a INTEGRAÇÃO real com a auto-configuração do Boot: a precedência das propriedades e a ordem dos
 * customizadores de cliente. Contexto mínimo (somente MongoAutoConfiguration). Os casos negativos falham
 * ANTES de existir qualquer MongoClient. Só o controle positivo cria um cliente, e ele aponta para
 * 127.0.0.1 (conexão lazy; nenhuma operação é executada).
 */
class MongoIsolationWiringTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(context ->
                    new MongoIsolationContextCustomizerFactory.Customizer().customizeContext(context, null))
            .withConfiguration(AutoConfigurations.of(MongoAutoConfiguration.class));

    @ParameterizedTest
    @ValueSource(strings = {
            "mongodb+srv://cluster.invalid/pt_test_x",
            "mongodb://evil.invalid:27017/pt_test_x",
            "mongodb://user:pw@127.0.0.1:27017/pt_test_x",
            "mongodb://localhost:27017/pt_test_x",
            "mongodb://127.0.0.1:27017/producao"
    })
    void aHostileUriFailsTheContextBeforeAnyClientIsCreated(String uri) {
        runner.withPropertyValues("spring.data.mongodb.uri=" + uri).run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure())).isInstanceOf(MongoIsolationRules.Violation.class);
        });
    }

    @Test
    void aCustomizerThatRunsLateStillCannotRedirectTheClientToARemoteHost() {
        runner.withUserConfiguration(LateRemoteHostConfiguration.class)
                .withPropertyValues("spring.data.mongodb.uri=mongodb://127.0.0.1:27017/pt_test_wiring")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(rootCause(context.getStartupFailure()))
                            .isInstanceOf(MongoIsolationRules.Violation.class);
                });
    }

    @Test
    void aLoopbackDisposableUriLoadsAndBuildsTheClient() {
        runner.withPropertyValues("spring.data.mongodb.uri=mongodb://127.0.0.1:27017/pt_test_wiring")
                .run(context -> assertThat(context).hasNotFailed().hasSingleBean(MongoClient.class));
    }

    private static Throwable rootCause(Throwable failure) {
        Throwable current = failure;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        return current;
    }

    @Configuration(proxyBeanMethods = false)
    static class LateRemoteHostConfiguration {

        @Bean
        MongoClientSettingsBuilderCustomizer lateRemoteHost() {
            return new LateRemoteHost();
        }
    }

    /** Roda quase por último (LOWEST_PRECEDENCE - 1) e tenta apontar o cliente para fora. */
    static final class LateRemoteHost implements MongoClientSettingsBuilderCustomizer, Ordered {

        @Override
        public int getOrder() {
            return Ordered.LOWEST_PRECEDENCE - 1;
        }

        @Override
        public void customize(MongoClientSettings.Builder builder) {
            builder.applyToClusterSettings(cluster -> cluster.hosts(List.of(new ServerAddress("evil.invalid", 27017))));
        }
    }
}
