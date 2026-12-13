package com.pedacinhodemaria.modules.order.webhook;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class WhatsAppOptOutKeywordsTest {

    @Test
    void explicitRequestsToStopAreRecognisedIgnoringCaseAccentsAndPunctuation() {
        for (String text : new String[]{"PARAR", "parar", "Parar!", "  parar  ", "Pare", "STOP", "stop.", "Sair", "descadastrar",
                "Não quero receber", "nao quero mais receber", "NÃO QUERO RECEBER MENSAGENS", "Não quero mais receber mensagens!!"}) {
            assertThat(WhatsAppOptOutKeywords.isOptOut(text)).as(text).isTrue();
        }
    }

    @Test
    void ordinaryConversationIsNeverTreatedAsARequestToStop() {
        for (String text : new String[]{null, "", "   ", "oi", "meu pedido já está pronto?", "quero parar de esperar", "pode parar na porta?",
                "não quero sair de casa", "cancelar pedido", "ok, obrigado", "paraíso", "stopping", "sair já", "parar parar"}) {
            assertThat(WhatsAppOptOutKeywords.isOptOut(text)).as(String.valueOf(text)).isFalse();
        }
    }
}
