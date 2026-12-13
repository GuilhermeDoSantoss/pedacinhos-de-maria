package com.pedacinhodemaria.modules.order.webhook;

import com.pedacinhodemaria.modules.order.webhook.WhatsAppWebhookVerification.Outcome;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class WhatsAppWebhookVerificationTest {

    private static final WhatsAppWebhookSettings SETTINGS =
            new WhatsAppWebhookSettings("segredo-do-app", "token-de-verificacao", WhatsAppWebhookSettings.DEFAULT_MAX_BODY_BYTES);

    @Test
    void aValidHandshakeEchoesTheChallenge() {
        WhatsAppWebhookVerification.Result result = WhatsAppWebhookVerification.verify(SETTINGS, "subscribe", "token-de-verificacao", "1158201444");

        assertThat(result.outcome()).isEqualTo(Outcome.OK);
        assertThat(result.challenge()).isEqualTo("1158201444");
    }

    @Test
    void aWrongOrMissingTokenIsRejectedAndNeverEchoesAnything() {
        for (String token : new String[]{null, "", "token-errado", "token-de-verificacao ", "TOKEN-DE-VERIFICACAO", "segredo-do-app"}) {
            WhatsAppWebhookVerification.Result result = WhatsAppWebhookVerification.verify(SETTINGS, "subscribe", token, "123");

            assertThat(result.outcome()).as("token: " + token).isEqualTo(Outcome.REJECTED);
            assertThat(result.challenge()).isNull();
        }
    }

    @Test
    void theAppSecretIsNeverAcceptedAsTheVerifyToken() {
        assertThat(WhatsAppWebhookVerification.verify(SETTINGS, "subscribe", "segredo-do-app", "123").outcome()).isEqualTo(Outcome.REJECTED);
    }

    @Test
    void theModeMustBeSubscribe() {
        for (String mode : new String[]{null, "", "unsubscribe", "SUBSCRIBE", "subscribe "}) {
            assertThat(WhatsAppWebhookVerification.verify(SETTINGS, mode, "token-de-verificacao", "123").outcome())
                    .as("modo: " + mode).isEqualTo(Outcome.REJECTED);
        }
    }

    @Test
    void theChallengeMustBePresentAndSafeToEcho() {
        for (String challenge : new String[]{null, "", "<script>alert(1)</script>", "a b", "x".repeat(201), "123\n456", "ñ"}) {
            assertThat(WhatsAppWebhookVerification.verify(SETTINGS, "subscribe", "token-de-verificacao", challenge).outcome())
                    .as("challenge: " + challenge).isEqualTo(Outcome.REJECTED);
        }
    }

    @Test
    void withoutAVerifyTokenConfiguredTheWebhookCannotBeSubscribedAndSaysSo() {
        WhatsAppWebhookSettings unconfigured = new WhatsAppWebhookSettings("segredo-do-app", "", WhatsAppWebhookSettings.DEFAULT_MAX_BODY_BYTES);

        assertThat(WhatsAppWebhookVerification.verify(unconfigured, "subscribe", "", "123").outcome()).isEqualTo(Outcome.NOT_CONFIGURED);
        assertThat(WhatsAppWebhookVerification.verify(unconfigured, "subscribe", null, "123").outcome()).isEqualTo(Outcome.NOT_CONFIGURED);
    }
}
