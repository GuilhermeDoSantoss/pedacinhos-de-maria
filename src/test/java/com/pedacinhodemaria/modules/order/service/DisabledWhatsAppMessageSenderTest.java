package com.pedacinhodemaria.modules.order.service;

import com.pedacinhodemaria.shared.exception.WhatsAppDisabledException;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DisabledWhatsAppMessageSenderTest {

    @Test
    void reportsItselfAsDisabledAndNeverSends() {
        DisabledWhatsAppMessageSender sender = new DisabledWhatsAppMessageSender();

        assertThat(sender.isEnabled()).isFalse();
        assertThatThrownBy(() -> sender.sendOrderReady("21999998888", "Maria", "PM-ABCDE"))
                .isInstanceOf(WhatsAppDisabledException.class)
                .satisfies(ex -> assertThat(((WhatsAppDisabledException) ex).getHttpStatus().value()).isEqualTo(503));
    }

    /**
     * Trava a regra "produção não envia sozinha": o adapter real só existe com enabled=true e o desativado vale
     * quando a propriedade falta ou é diferente de true. Se alguém inverter isso, o envio passaria a ligar sozinho.
     */
    @Test
    void theRealAdapterNeedsAnExplicitTrueAndTheDisabledOneIsTheDefault() {
        ConditionalOnProperty real = WhatsAppCloudApiMessageSender.class.getAnnotation(ConditionalOnProperty.class);
        ConditionalOnProperty disabled = DisabledWhatsAppMessageSender.class.getAnnotation(ConditionalOnProperty.class);

        assertThat(real.prefix()).isEqualTo("app.whatsapp");
        assertThat(real.name()).containsExactly("enabled");
        assertThat(real.havingValue()).isEqualTo("true");
        assertThat(real.matchIfMissing()).isFalse();

        assertThat(disabled.prefix()).isEqualTo("app.whatsapp");
        assertThat(disabled.name()).containsExactly("enabled");
        assertThat(disabled.havingValue()).isEqualTo("false");
        assertThat(disabled.matchIfMissing()).as("sem a propriedade, o envio fica desligado").isTrue();
    }
}
