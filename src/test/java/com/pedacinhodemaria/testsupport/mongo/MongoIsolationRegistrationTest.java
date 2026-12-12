package com.pedacinhodemaria.testsupport.mongo;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.List;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * N2: prova o MECANISMO DE REGISTRO. Sem a linha em META-INF/spring.factories o Spring TestContext nunca
 * chamaria a fábrica, e a proteção não existiria em nenhum teste. Não sobe contexto nem usa rede.
 */
class MongoIsolationRegistrationTest {

    private static final String KEY = "org.springframework.test.context.ContextCustomizerFactory";
    private static final String FACTORY = MongoIsolationContextCustomizerFactory.class.getName();

    @Test
    void theFactoryIsRegisteredInSpringFactories() throws IOException {
        Enumeration<URL> resources = getClass().getClassLoader().getResources("META-INF/spring.factories");
        boolean registered = false;
        while (resources.hasMoreElements()) {
            Properties properties = new Properties();
            try (InputStream in = resources.nextElement().openStream()) {
                properties.load(in);
            }
            String value = properties.getProperty(KEY);
            if (value != null && Arrays.stream(value.split(",")).map(String::trim).anyMatch(FACTORY::equals)) {
                registered = true;
            }
        }
        assertThat(registered)
                .as("%s precisa estar listada em META-INF/spring.factories sob %s", FACTORY, KEY)
                .isTrue();
    }

    @Test
    void theFactoryProvidesACustomizerForAnyTestClass() {
        MongoIsolationContextCustomizerFactory factory = new MongoIsolationContextCustomizerFactory();

        assertThat(factory.createContextCustomizer(Object.class, List.of()))
                .isInstanceOf(MongoIsolationContextCustomizerFactory.Customizer.class);
    }

    @Test
    void customizersAreEqualSoTheContextCacheIsNotFragmented() {
        MongoIsolationContextCustomizerFactory.Customizer first = new MongoIsolationContextCustomizerFactory.Customizer();
        MongoIsolationContextCustomizerFactory.Customizer second = new MongoIsolationContextCustomizerFactory.Customizer();

        assertThat(first).isEqualTo(second).hasSameHashCodeAs(second);
    }
}
