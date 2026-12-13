package com.pedacinhodemaria.modules.order.webhook;

import org.junit.jupiter.api.Test;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.core.Ordered;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** O binding efetivo das variáveis de ambiente para as propriedades e o registro do filtro. */
class WhatsAppWebhookConfigTest {

    private static StandardEnvironment environment(Map<String, Object> variables) {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().replace("systemEnvironment", new SystemEnvironmentPropertySource("systemEnvironment", variables));
        return environment;
    }

    @Test
    void theEnvironmentVariablesBindToTheDocumentedProperties() {
        StandardEnvironment environment = environment(Map.of(
                "APP_WHATSAPP_APP_SECRET", "segredo-do-app",
                "APP_WHATSAPP_WEBHOOK_VERIFY_TOKEN", "token-de-verificacao",
                "APP_WHATSAPP_WEBHOOK_MAX_BODY_BYTES", "262144"));

        assertThat(environment.resolvePlaceholders("${app.whatsapp.app-secret:}")).isEqualTo("segredo-do-app");
        assertThat(environment.resolvePlaceholders("${app.whatsapp.webhook-verify-token:}")).isEqualTo("token-de-verificacao");
        assertThat(environment.resolvePlaceholders("${app.whatsapp.webhook-max-body-bytes:1048576}")).isEqualTo("262144");
    }

    @Test
    void withoutTheVariablesTheDefaultsLeaveTheWebhookClosed() {
        StandardEnvironment environment = environment(Map.of());

        String secret = environment.resolvePlaceholders("${app.whatsapp.app-secret:}");
        String token = environment.resolvePlaceholders("${app.whatsapp.webhook-verify-token:}");
        WhatsAppWebhookSettings settings = new WhatsAppWebhookConfig().whatsAppWebhookSettings(secret, token,
                Integer.parseInt(environment.resolvePlaceholders("${app.whatsapp.webhook-max-body-bytes:" + WhatsAppWebhookSettings.DEFAULT_MAX_BODY_BYTES + "}")));

        assertThat(settings.signatureConfigured()).isFalse();
        assertThat(settings.verificationConfigured()).isFalse();
        assertThat(settings.maxBodyBytes()).isEqualTo(1_048_576);
    }

    @Test
    void theFilterIsRegisteredOnlyForTheWebhookPathRightAfterTheEarliestFilters() {
        WhatsAppWebhookConfig config = new WhatsAppWebhookConfig();
        WhatsAppWebhookSettings settings = config.whatsAppWebhookSettings("s", "t", 2_048);

        FilterRegistrationBean<WhatsAppWebhookFilter> registration = config.whatsAppWebhookFilterRegistration(settings);

        assertThat(registration.getUrlPatterns()).containsExactly("/webhooks/whatsapp");
        assertThat(registration.getOrder()).isEqualTo(Ordered.HIGHEST_PRECEDENCE + 2);
        assertThat(registration.getFilter()).isInstanceOf(WhatsAppWebhookFilter.class);
    }
}
