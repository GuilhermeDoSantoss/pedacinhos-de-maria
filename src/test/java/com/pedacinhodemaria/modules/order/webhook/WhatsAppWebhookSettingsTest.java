package com.pedacinhodemaria.modules.order.webhook;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WhatsAppWebhookSettingsTest {

    private static final int MAX = WhatsAppWebhookSettings.DEFAULT_MAX_BODY_BYTES;

    @Test
    void withoutAnyValueEverythingIsClosed() {
        for (String blank : new String[]{null, ""}) {
            WhatsAppWebhookSettings settings = new WhatsAppWebhookSettings(blank, blank, MAX);

            assertThat(settings.signatureConfigured()).isFalse();
            assertThat(settings.verificationConfigured()).isFalse();
        }
    }

    @Test
    void eachSecretConfiguresOnlyItsOwnProtection() {
        assertThat(new WhatsAppWebhookSettings("segredo-do-app", "", MAX).signatureConfigured()).isTrue();
        assertThat(new WhatsAppWebhookSettings("segredo-do-app", "", MAX).verificationConfigured()).isFalse();
        assertThat(new WhatsAppWebhookSettings("", "token-de-verificacao", MAX).verificationConfigured()).isTrue();
        assertThat(new WhatsAppWebhookSettings("", "token-de-verificacao", MAX).signatureConfigured()).isFalse();
    }

    @Test
    void theAppSecretAndTheVerifyTokenMustBeDifferentWithoutRevealingThem() {
        assertThatThrownBy(() -> new WhatsAppWebhookSettings("mesmo-valor-secreto", "mesmo-valor-secreto", MAX))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("devem ser diferentes")
                .hasMessageNotContaining("mesmo-valor-secreto");
    }

    @Test
    void valuesWithWhitespaceAreRefusedBecauseTheyAreAlmostCertainlyACopyPasteMistake() {
        assertThatThrownBy(() -> new WhatsAppWebhookSettings("segredo com espaco", "", MAX)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new WhatsAppWebhookSettings("", "token\n", MAX)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void theBodyLimitMustStayInsideASaneRange() {
        assertThat(new WhatsAppWebhookSettings("s", "t", 1_024).maxBodyBytes()).isEqualTo(1_024);
        assertThat(new WhatsAppWebhookSettings("s", "t", 4_194_304).maxBodyBytes()).isEqualTo(4_194_304);
        for (int bad : new int[]{0, -1, 1_023, 4_194_305, Integer.MAX_VALUE}) {
            assertThatThrownBy(() -> new WhatsAppWebhookSettings("s", "t", bad)).as("limite " + bad).isInstanceOf(IllegalStateException.class);
        }
    }
}
