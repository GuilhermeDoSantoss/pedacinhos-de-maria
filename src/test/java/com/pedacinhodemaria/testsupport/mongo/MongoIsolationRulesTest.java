package com.pedacinhodemaria.testsupport.mongo;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** N1: matriz negativa e positiva da política. Java puro: sem Spring, sem driver, sem rede. */
class MongoIsolationRulesTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "mongodb://127.0.0.1:27017/pt_test_surefire",
            "mongodb://127.0.0.1/pt_test_x",
            "mongodb://127.0.0.1:27018/pt_test_x?directConnection=true",
            "mongodb://127.0.0.1:27017,127.0.0.1:27018/pt_test_x?replicaSet=rs0"
    })
    void acceptsLoopbackUrisWithADisposableDatabase(String uri) {
        assertThatCode(() -> MongoIsolationRules.requireDisposableUri(uri)).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "mongodb+srv://cluster.invalid/pt_test_x",
            "mongodb+srv://127.0.0.1/pt_test_x",
            "mongodb://evil.invalid/pt_test_x",
            "mongodb://abc12.mongodb.net/pt_test_x",
            "mongodb://localhost/pt_test_x",
            "mongodb://127.0.0.1.evil.invalid/pt_test_x",
            "mongodb://127.0.0.1@evil.invalid/pt_test_x",
            "mongodb://user:pw@127.0.0.1/pt_test_x",
            "mongodb://user@127.0.0.1/pt_test_x",
            "mongodb://127.0.0.1:27017,evil.invalid:27017/pt_test_x",
            "mongodb://evil.invalid,127.0.0.1/pt_test_x",
            "mongodb://[::1]:27017/pt_test_x",
            "mongodb://10.0.0.5/pt_test_x",
            "mongodb://0.0.0.0/pt_test_x",
            "mongodb://127.1/pt_test_x",
            "mongodb://2130706433/pt_test_x",
            "mongodb://127.0.0.1./pt_test_x",
            "mongodb://127.0.0.1:99999999/pt_test_x",
            "MONGODB://127.0.0.1/pt_test_x",
            " mongodb://127.0.0.1/pt_test_x",
            "http://127.0.0.1/pt_test_x",
            "mongodb://127.0.0.1",
            "mongodb://127.0.0.1/",
            "mongodb://127.0.0.1/orders",
            "mongodb://127.0.0.1/test",
            "mongodb://127.0.0.1/pt_test_",
            "mongodb://127.0.0.1/PT_TEST_x",
            "mongodb://127.0.0.1/pt_test_x y",
            "mongodb://127.0.0.1/pt_test_x%2f",
            "mongodb://127.0.0.1?x=1",
            "mongodb://127.0.0.1:27017#/pt_test_x",
            "",
            "   "
    })
    void rejectsEverythingThatIsNotALoopbackDisposableUri(String uri) {
        assertThatThrownBy(() -> MongoIsolationRules.requireDisposableUri(uri))
                .isInstanceOf(MongoIsolationRules.Violation.class);
    }

    @Test
    void rejectsANullUri() {
        assertThatThrownBy(() -> MongoIsolationRules.requireDisposableUri(null))
                .isInstanceOf(MongoIsolationRules.Violation.class);
    }

    @Test
    void theViolationMessageNeverRepeatsTheHostCredentialsOrUri() {
        String hostile = "mongodb://admin:SEGREDO-123@evil-host.invalid/producao";
        assertThatThrownBy(() -> MongoIsolationRules.requireDisposableUri(hostile))
                .isInstanceOf(MongoIsolationRules.Violation.class)
                .satisfies(ex -> assertThat(ex.getMessage())
                        .doesNotContain("SEGREDO-123")
                        .doesNotContain("evil-host")
                        .doesNotContain("admin")
                        .doesNotContain("producao"));
    }

    @Test
    void acceptsOnlyDisposableDatabaseNames() {
        assertThatCode(() -> MongoIsolationRules.requireDisposableDatabase("pt_test_x")).doesNotThrowAnyException();
        for (String bad : new String[]{null, "", "orders", "test", "pt_test_", "PT_TEST_x", "pt_test_a-b"}) {
            assertThatThrownBy(() -> MongoIsolationRules.requireDisposableDatabase(bad))
                    .as("banco '%s'", bad)
                    .isInstanceOf(MongoIsolationRules.Violation.class);
        }
    }

    @Test
    void acceptsAClusterMadeOnlyOfTheLoopbackHost() {
        assertThatCode(() -> MongoIsolationRules.requireLoopbackCluster(List.of("127.0.0.1"), null, false))
                .doesNotThrowAnyException();
        assertThatCode(() -> MongoIsolationRules.requireLoopbackCluster(List.of("127.0.0.1", "127.0.0.1"), null, false))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsAnyOtherClusterShape() {
        assertViolation(List.of("evil.invalid"), null, false);
        assertViolation(List.of("localhost"), null, false);
        assertViolation(List.of("127.0.0.1", "evil.invalid"), null, false);
        assertViolation(List.of("abc12.mongodb.net"), null, false);
        assertViolation(List.of("::1"), null, false);
        assertViolation(List.of("127.0.0.1"), "cluster0.abc12.mongodb.net", false);
        assertViolation(List.of("127.0.0.1"), null, true);
        assertViolation(List.of(), null, false);
        assertViolation(null, null, false);
    }

    @Test
    void connectionPropertiesAreLocalOnly() {
        assertThatCode(() -> MongoIsolationRules.requireLocalOnlyConnectionProperties(null, null, null, null, null))
                .doesNotThrowAnyException();
        assertThatCode(() -> MongoIsolationRules.requireLocalOnlyConnectionProperties("127.0.0.1", " ", "", null, null))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> MongoIsolationRules.requireLocalOnlyConnectionProperties("evil.invalid", null, null, null, null))
                .isInstanceOf(MongoIsolationRules.Violation.class);
        assertThatThrownBy(() -> MongoIsolationRules.requireLocalOnlyConnectionProperties("localhost", null, null, null, null))
                .isInstanceOf(MongoIsolationRules.Violation.class);
        assertThatThrownBy(() -> MongoIsolationRules.requireLocalOnlyConnectionProperties(null, "u", null, null, null))
                .isInstanceOf(MongoIsolationRules.Violation.class);
        assertThatThrownBy(() -> MongoIsolationRules.requireLocalOnlyConnectionProperties(null, null, "p", null, null))
                .isInstanceOf(MongoIsolationRules.Violation.class);
        assertThatThrownBy(() -> MongoIsolationRules.requireLocalOnlyConnectionProperties(null, null, null, "rs0", null))
                .isInstanceOf(MongoIsolationRules.Violation.class);
        assertThatThrownBy(() -> MongoIsolationRules.requireLocalOnlyConnectionProperties(null, null, null, null, "admin"))
                .isInstanceOf(MongoIsolationRules.Violation.class);
    }

    private static void assertViolation(List<String> hosts, String srvHost, boolean credential) {
        assertThatThrownBy(() -> MongoIsolationRules.requireLoopbackCluster(hosts, srvHost, credential))
                .as("hosts=%s srv=%s cred=%s", hosts, srvHost, credential)
                .isInstanceOf(MongoIsolationRules.Violation.class);
    }
}
