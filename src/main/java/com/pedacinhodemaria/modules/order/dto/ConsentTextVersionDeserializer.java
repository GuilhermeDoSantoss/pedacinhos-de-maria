package com.pedacinhodemaria.modules.order.dto;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;

import java.io.IOException;
import java.util.regex.Pattern;

/**
 * Lê a versão do texto de autorização sem nunca derrubar o pedido: só um texto curto, no formato de um rótulo de
 * versão (letras, dígitos, ponto, hífen e sublinhado, até 32 caracteres), é mantido. Qualquer outra coisa (texto
 * longo, com símbolos, número, lista, objeto) vira null, isto é, "não informado": o cliente não autorizou, mas o
 * pedido segue. Isso evita que um campo opcional de consentimento produza 400 e, ao mesmo tempo, impede que um
 * valor arbitrário seja guardado, registrado em log ou gravado no pedido.
 */
public class ConsentTextVersionDeserializer extends JsonDeserializer<String> {

    static final int MAX_LENGTH = 32;
    private static final Pattern LABEL = Pattern.compile("[A-Za-z0-9._-]{1," + MAX_LENGTH + "}");

    @Override
    public String deserialize(JsonParser parser, DeserializationContext context) throws IOException {
        if (parser.currentToken() == JsonToken.VALUE_STRING) {
            String text = parser.getText();
            return text != null && LABEL.matcher(text).matches() ? text : null;
        }
        parser.skipChildren();
        return null;
    }
}
