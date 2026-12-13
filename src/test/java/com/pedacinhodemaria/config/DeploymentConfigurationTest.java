package com.pedacinhodemaria.config;

import com.pedacinhodemaria.modules.payment.gateway.FakePaymentGateway;
import com.pedacinhodemaria.modules.payment.gateway.OpenPixPaymentGateway;
import com.pedacinhodemaria.modules.payment.gateway.UnavailablePaymentGateway;
import com.pedacinhodemaria.modules.payment.service.GatewayOnlinePaymentAvailability;
import com.pedacinhodemaria.modules.payment.service.OnlinePaymentAvailability;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.PropertySourcesPropertyResolver;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Os arquivos de configuração VERSIONADOS (application.yml e render.yaml), lidos como estão no repositório e sem
 * nenhuma variável de ambiente: o que acontece quando ninguém escolhe um provedor, e o que o Render precisa
 * receber para o serviço subir. Nenhum valor de segredo é lido ou comparado aqui, só nomes de chaves.
 */
class DeploymentConfigurationTest {

    private static final Pattern REQUIRED_VARIABLE = Pattern.compile("\\$\\{([A-Z0-9_]+)}");
    private static final Set<String> NEVER_VERSIONED = Set.of(
            "PAYMENT_PROVIDER", "APP_PAYMENT_PROVIDER", "APP_PAYMENT_ONLINE_CREATION_ENABLED",
            "APP_PAYMENT_SIMULATION_ALLOWED", "APP_OPENPIX_APP_ID", "APP_OPENPIX_BASE_URL");

    /** Só o application.yml versionado: sem variáveis de ambiente, propriedades de sistema ou perfis. */
    private static PropertySourcesPropertyResolver versionedApplicationYml() throws IOException {
        MutablePropertySources sources = new MutablePropertySources();
        for (PropertySource<?> source : new YamlPropertySourceLoader()
                .load("application.yml", new ClassPathResource("application.yml"))) {
            sources.addLast(source);
        }
        return new PropertySourcesPropertyResolver(sources);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> renderEnvVars() throws IOException {
        List<PropertySource<?>> loaded = new YamlPropertySourceLoader()
                .load("render.yaml", new FileSystemResource(Path.of("render.yaml")));
        Map<String, Object> flat = (Map<String, Object>) loaded.get(0).getSource();
        return flat.keySet().stream()
                .filter(key -> key.matches("services\\[0]\\.envVars\\[\\d+]\\.key"))
                .map(key -> {
                    String prefix = key.substring(0, key.length() - "key".length());
                    return Map.<String, Object>of(
                            "key", String.valueOf(flat.get(key)),
                            "hasValue", flat.containsKey(prefix + "value") || flat.containsKey(prefix + "generateValue"),
                            "sync", String.valueOf(flat.get(prefix + "sync")));
                })
                .collect(Collectors.toList());
    }

    @Test
    void withoutAnExplicitChoiceTheVersionedConfigurationSelectsNoProvider() throws IOException {
        PropertySourcesPropertyResolver yml = versionedApplicationYml();

        assertThat(yml.getProperty("app.payment.provider")).isEmpty();
        assertThat(yml.containsProperty("app.payment.online.creation-enabled")).isFalse();
        assertThat(yml.containsProperty("app.payment.simulation.allowed")).isFalse();
    }

    @Test
    void theVersionedDefaultStartsInProductionWithOnlinePaymentClosedAndNoSimulatedGateway() throws IOException {
        String versionedDefault = versionedApplicationYml().getProperty("app.payment.provider");

        new ApplicationContextRunner()
                .withBean(RestClient.Builder.class, RestClient::builder)
                .withUserConfiguration(PaymentProviderSelection.class, GatewayOnlinePaymentAvailability.class,
                        FakePaymentGateway.class, UnavailablePaymentGateway.class, OpenPixPaymentGateway.class)
                .withPropertyValues("app.payment.provider=" + versionedDefault, "spring.profiles.active=prod")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(UnavailablePaymentGateway.class);
                    assertThat(context).doesNotHaveBean(FakePaymentGateway.class);
                    assertThat(context).doesNotHaveBean(OpenPixPaymentGateway.class);
                    assertThat(context.getBean(PaymentProviderSelection.class).creationAuthorized()).isFalse();
                    assertThat(context.getBean(OnlinePaymentAvailability.class).isAvailable()).isFalse();
                });
    }

    @Test
    void everyVariableTheApplicationCannotStartWithoutIsDeclaredInTheRenderBlueprintAsAManualSecret()
            throws IOException {
        String yml = Files.readString(Path.of("src/main/resources/application.yml"), StandardCharsets.UTF_8);
        Matcher matcher = REQUIRED_VARIABLE.matcher(yml.replaceAll("(?m)^\\s*#.*$", ""));
        Set<String> required = new java.util.TreeSet<>();
        while (matcher.find()) {
            required.add(matcher.group(1));
        }
        assertThat(required).contains("JWT_SECRET", "MONGODB_URI", "PAYMENT_EVENTS_HMAC_SECRET");

        Map<String, Map<String, Object>> declared = renderEnvVars().stream()
                .collect(Collectors.toMap(entry -> (String) entry.get("key"), entry -> entry));

        assertThat(declared.keySet()).containsAll(required);
        for (String name : required) {
            assertThat(declared.get(name).get("hasValue")).as(name + " nunca tem valor versionado").isEqualTo(false);
            assertThat(declared.get(name).get("sync")).as(name + " é preenchida no painel").isEqualTo("false");
        }
    }

    @Test
    void theRenderBlueprintNeverSelectsAProviderNorOpensChargeCreation() throws IOException {
        assertThat(renderEnvVars()).extracting(entry -> (String) entry.get("key"))
                .doesNotContainAnyElementsOf(NEVER_VERSIONED);
    }

    /**
     * A documentação OpenAPI descreve todas as rotas, inclusive /internal/payments e /api/v1/admin. Em produção ela
     * não é publicada: o perfil prod desliga o springdoc (a rota passa a não existir), e dev continua com ela.
     */
    @Test
    void theProductionProfileDoesNotPublishTheApiDocumentation() throws IOException {
        MutablePropertySources sources = new MutablePropertySources();
        for (PropertySource<?> source : new YamlPropertySourceLoader()
                .load("application-prod.yml", new ClassPathResource("application-prod.yml"))) {
            sources.addLast(source);
        }
        PropertySourcesPropertyResolver prod = new PropertySourcesPropertyResolver(sources);

        assertThat(prod.getProperty("springdoc.api-docs.enabled", Boolean.class)).isFalse();
        assertThat(prod.getProperty("springdoc.swagger-ui.enabled", Boolean.class)).isFalse();
        assertThat(versionedApplicationYml().getProperty("springdoc.api-docs.enabled")).isNull();
    }
}
