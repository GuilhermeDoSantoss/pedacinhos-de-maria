package com.pedacinhodemaria.modules.order.dto;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;

import java.io.IOException;

/**
 * Lê um booleano sem coerção: só os literais JSON true e false valem. Texto ("true", "sim"), número, lista ou
 * objeto não são interpretados como autorização nem derrubam a requisição: viram null, isto é, "não informado".
 * Serve ao consentimento, onde um valor inválido deve significar "não autorizou" e nunca bloquear o pedido.
 */
public class StrictBooleanDeserializer extends JsonDeserializer<Boolean> {

    @Override
    public Boolean deserialize(JsonParser parser, DeserializationContext context) throws IOException {
        JsonToken token = parser.currentToken();
        if (token == JsonToken.VALUE_TRUE) {
            return Boolean.TRUE;
        }
        if (token == JsonToken.VALUE_FALSE) {
            return Boolean.FALSE;
        }
        parser.skipChildren();
        return null;
    }
}
