package com.pedacinhodemaria.modules.order.webhook;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Set;

/**
 * Reconhece, na mensagem que o cliente RESPONDE no WhatsApp, um pedido explícito de parar de receber avisos.
 * Comparação exata, depois de ignorar maiúsculas, acentos e pontuação: "Parar!" vale, "quero parar de esperar" não.
 * É de propósito conservador: um falso positivo só deixa de avisar uma pessoa, mas nenhuma conversa é interpretada.
 * Não há chatbot: o texto recebido é avaliado e descartado, nunca é gravado nem registrado em log.
 */
public final class WhatsAppOptOutKeywords {

    private static final Set<String> REQUESTS = Set.of(
            "parar", "pare", "stop", "sair", "descadastrar",
            "nao quero receber", "nao quero mais receber",
            "nao quero receber mensagens", "nao quero mais receber mensagens");

    private WhatsAppOptOutKeywords() {
    }

    public static boolean isOptOut(String text) {
        if (text == null) {
            return false;
        }
        String normalized = Normalizer.normalize(text, Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "")
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", " ")
                .trim();
        return REQUESTS.contains(normalized);
    }
}
