package com.pedacinhodemaria.testsupport.mongo;

import com.mongodb.MongoClientSettings;
import com.mongodb.MongoCredential;
import com.mongodb.ServerAddress;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.Ordered;
import org.springframework.mock.env.MockEnvironment;

import java.util.Arrays;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Comportamento das duas barreiras. Usa um GenericApplicationContext NUNCA atualizado (sem refresh, sem beans,
 * sem MongoClient) e MongoClientSettings.Builder (objeto de configuração, não abre conexão).
 */
class MongoIsolationGuardTest {

    private static final String GUARD = MongoIsolationContextCustomizerFactory.Customizer.GUARD_BEAN_NAME;

    private static GenericApplicationContext contextWith(Map<String, String> properties) {
        MockEnvironment environment = new MockEnvironment();
        properties.forEach(environment::setProperty);
        GenericApplicationContext context = new GenericApplicationContext();
        context.setEnvironment(environment);
        return context;
    }

    private static void customize(GenericApplicationContext context) {
        new MongoIsolationContextCustomizerFactory.Customizer().customizeContext(context, null);
    }

    // ---------- barreira 1: propriedades efetivas, antes do refresh ----------

    @Test
    void aCleanEnvironmentRegistersTheClientGuard() {
        GenericApplicationContext context = contextWith(Map.of());

        customize(context);

        assertThat(context.getBeanFactory().getSingleton(GUARD))
                .isInstanceOf(MongoIsolationContextCustomizerFactory.ClientGuard.class);
    }

    @Test
    void aLoopbackDisposableUriIsAccepted() {
        GenericApplicationContext context = contextWith(
                Map.of("spring.data.mongodb.uri", "mongodb://127.0.0.1:27017/pt_test_guard"));

        assertThatCode(() -> customize(context)).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "mongodb+srv://cluster.invalid/pt_test_x",
            "mongodb://evil.invalid/pt_test_x",
            "mongodb://abc12.mongodb.net/pt_test_x",
            "mongodb://localhost/pt_test_x",
            "mongodb://user:pw@127.0.0.1/pt_test_x",
            "mongodb://127.0.0.1/orders"
    })
    void aHostileUriIsRejectedBeforeAnyBeanExists(String uri) {
        GenericApplicationContext context = contextWith(Map.of("spring.data.mongodb.uri", uri));

        assertThatThrownBy(() -> customize(context)).isInstanceOf(MongoIsolationRules.Violation.class);
        assertThat(context.getBeanFactory().containsSingleton(GUARD)).isFalse();
    }

    @ParameterizedTest
    @CsvSource({
            "spring.data.mongodb.host, evil.invalid",
            "spring.data.mongodb.host, localhost",
            "spring.data.mongodb.username, admin",
            "spring.data.mongodb.password, segredo",
            "spring.data.mongodb.authentication-database, admin",
            "spring.data.mongodb.replica-set-name, rs0",
            "spring.data.mongodb.database, orders"
    })
    void aHostileAlternativePropertyIsRejected(String key, String value) {
        GenericApplicationContext context = contextWith(Map.of(key, value));

        assertThatThrownBy(() -> customize(context)).isInstanceOf(MongoIsolationRules.Violation.class);
    }

    @Test
    void anUnresolvedPlaceholderIsTreatedAsAbsent() {
        GenericApplicationContext context = contextWith(
                Map.of("spring.data.mongodb.uri", "${S35_VARIAVEL_QUE_NAO_EXISTE}"));

        assertThatCode(() -> customize(context)).doesNotThrowAnyException();
    }

    @Test
    void aBlankUriIsTreatedAsAbsent() {
        GenericApplicationContext context = contextWith(Map.of("spring.data.mongodb.uri", "  "));

        assertThatCode(() -> customize(context)).doesNotThrowAnyException();
    }

    @Test
    void applyingTheCustomizerTwiceDoesNotRegisterTheGuardTwice() {
        GenericApplicationContext context = contextWith(Map.of());

        customize(context);

        assertThatCode(() -> customize(context)).doesNotThrowAnyException();
    }

    // ---------- barreira 2: estado final das MongoClientSettings ----------

    private final MongoIsolationContextCustomizerFactory.ClientGuard guard =
            new MongoIsolationContextCustomizerFactory.ClientGuard();

    private static MongoClientSettings.Builder settingsFor(String... hosts) {
        return MongoClientSettings.builder().applyToClusterSettings(cluster ->
                cluster.hosts(Arrays.stream(hosts).map(host -> new ServerAddress(host, 27017)).toList()));
    }

    @Test
    void theClientGuardRunsLast() {
        assertThat(guard.getOrder()).isEqualTo(Ordered.LOWEST_PRECEDENCE);
    }

    @Test
    void aLoopbackClientIsAccepted() {
        assertThatCode(() -> guard.customize(settingsFor("127.0.0.1"))).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(strings = {"evil.invalid", "localhost", "10.0.0.5", "abc12.mongodb.net"})
    void aRemoteClientIsRejected(String host) {
        assertThatThrownBy(() -> guard.customize(settingsFor(host))).isInstanceOf(MongoIsolationRules.Violation.class);
    }

    @Test
    void aClientWithAnyRemoteHostAmongSeveralIsRejected() {
        assertThatThrownBy(() -> guard.customize(settingsFor("127.0.0.1", "evil.invalid")))
                .isInstanceOf(MongoIsolationRules.Violation.class);
    }

    @Test
    void aClientWithCredentialsIsRejected() {
        MongoClientSettings.Builder builder = settingsFor("127.0.0.1")
                .credential(MongoCredential.createCredential("user", "admin", "pw".toCharArray()));

        assertThatThrownBy(() -> guard.customize(builder)).isInstanceOf(MongoIsolationRules.Violation.class);
    }
}
