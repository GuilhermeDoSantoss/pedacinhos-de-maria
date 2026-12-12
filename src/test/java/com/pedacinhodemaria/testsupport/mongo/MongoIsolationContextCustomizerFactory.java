package com.pedacinhodemaria.testsupport.mongo;

import com.mongodb.MongoClientSettings;
import com.mongodb.ServerAddress;
import com.mongodb.connection.ClusterSettings;
import org.springframework.boot.autoconfigure.mongo.MongoClientSettingsBuilderCustomizer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
import org.springframework.test.context.ContextConfigurationAttributes;
import org.springframework.test.context.ContextCustomizer;
import org.springframework.test.context.ContextCustomizerFactory;
import org.springframework.test.context.MergedContextConfiguration;

import java.util.List;

/**
 * Registrado em src/test/resources/META-INF/spring.factories: o Spring TestContext o aplica a TODO contexto
 * de teste (@SpringBootTest, @WebMvcTest, @DataMongoTest...). Duas barreiras independentes:
 *
 * 1. {@link Customizer}: roda depois de application.yml, variáveis de ambiente, propriedades de sistema e
 *    propriedades de teste terem sido mescladas, e ANTES do refresh. Valida o valor EFETIVO das propriedades
 *    de conexão. Nenhum cliente (nem ConnectionString/DNS de mongodb+srv) existe nesse momento.
 * 2. {@link ClientGuard}: customizador do cliente com a MENOR precedência, executado por último. Valida o
 *    estado FINAL das MongoClientSettings, mesmo que outro customizador tenha mudado hosts ou credenciais.
 *
 * Ele valida e aborta; nunca substitui valores (para não mascarar um ambiente mal configurado).
 * A neutralização da URI fica no Surefire (pom.xml) e no script de execução.
 */
public class MongoIsolationContextCustomizerFactory implements ContextCustomizerFactory {

    @Override
    public ContextCustomizer createContextCustomizer(Class<?> testClass,
                                                     List<ContextConfigurationAttributes> configAttributes) {
        return new Customizer();
    }

    static final class Customizer implements ContextCustomizer {

        static final String GUARD_BEAN_NAME = "mongoIsolationClientGuard";

        @Override
        public void customizeContext(ConfigurableApplicationContext context, MergedContextConfiguration mergedConfig) {
            Environment env = context.getEnvironment();

            String uri = property(env, "spring.data.mongodb.uri");
            if (uri != null) {
                MongoIsolationRules.requireDisposableUri(uri);
            }
            String database = property(env, "spring.data.mongodb.database");
            if (database != null) {
                MongoIsolationRules.requireDisposableDatabase(database);
            }
            MongoIsolationRules.requireLocalOnlyConnectionProperties(
                    property(env, "spring.data.mongodb.host"),
                    property(env, "spring.data.mongodb.username"),
                    property(env, "spring.data.mongodb.password"),
                    property(env, "spring.data.mongodb.replica-set-name"),
                    property(env, "spring.data.mongodb.authentication-database"));

            if (!context.getBeanFactory().containsSingleton(GUARD_BEAN_NAME)) {
                context.getBeanFactory().registerSingleton(GUARD_BEAN_NAME, new ClientGuard());
            }
        }

        /** Placeholder não resolvido ou valor em branco = propriedade ausente (o Boot falharia ao usá-la). */
        private static String property(Environment env, String key) {
            try {
                String value = env.getProperty(key);
                return value == null || value.isBlank() ? null : value;
            } catch (IllegalArgumentException unresolvedPlaceholder) {
                return null;
            }
        }

        @Override
        public boolean equals(Object other) {
            return other != null && getClass() == other.getClass();
        }

        @Override
        public int hashCode() {
            return getClass().hashCode();
        }
    }

    static final class ClientGuard implements MongoClientSettingsBuilderCustomizer, Ordered {

        @Override
        public int getOrder() {
            return Ordered.LOWEST_PRECEDENCE;
        }

        @Override
        public void customize(MongoClientSettings.Builder builder) {
            MongoClientSettings settings = builder.build();
            ClusterSettings cluster = settings.getClusterSettings();
            List<String> hosts = cluster.getHosts().stream().map(ServerAddress::getHost).toList();
            MongoIsolationRules.requireLoopbackCluster(hosts, cluster.getSrvHost(), settings.getCredential() != null);
        }
    }
}
