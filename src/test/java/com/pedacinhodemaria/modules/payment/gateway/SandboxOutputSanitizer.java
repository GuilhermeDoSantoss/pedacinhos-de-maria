package com.pedacinhodemaria.modules.payment.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Remove da saída do smoke test o que não deve ir para console ou log de CI:
 * o QR code completo (texto e imagem) e a query string de qualquer URL
 * (ticket_url carrega parâmetros de acesso). IDs, status e datas são mantidos.
 */
final class SandboxOutputSanitizer {

    private static final Set<String> OMITTED_VALUES = Set.of("qr_code", "qr_code_base64");

    private SandboxOutputSanitizer() {
    }

    /** Devolve JSON formatado e sanitizado, ou só o tamanho se o corpo não for JSON. */
    static String sanitizeBody(ObjectMapper mapper, String rawBody) {
        try {
            return mapper.writerWithDefaultPrettyPrinter().writeValueAsString(sanitize(mapper.readTree(rawBody)));
        } catch (Exception ex) {
            return "<corpo não-JSON, " + (rawBody == null ? 0 : rawBody.length()) + " caracteres>";
        }
    }

    /** Não altera o nó recebido. */
    static JsonNode sanitize(JsonNode json) {
        JsonNode copy = json.deepCopy();
        sanitizeInPlace(copy);
        return copy;
    }

    private static void sanitizeInPlace(JsonNode node) {
        if (node instanceof ObjectNode object) {
            List<String> names = new ArrayList<>();
            object.fieldNames().forEachRemaining(names::add);
            for (String name : names) {
                JsonNode value = object.get(name);
                if (value.isTextual() && OMITTED_VALUES.contains(name)) {
                    object.put(name, "<omitido, " + value.asText().length() + " caracteres>");
                } else if (value.isTextual() && name.endsWith("_url")) {
                    object.put(name, withoutQuery(value.asText()));
                } else {
                    sanitizeInPlace(value);
                }
            }
        } else if (node.isArray()) {
            node.forEach(SandboxOutputSanitizer::sanitizeInPlace);
        }
    }

    private static String withoutQuery(String url) {
        int query = url.indexOf('?');
        return query < 0 ? url : url.substring(0, query) + "?<parâmetros omitidos>";
    }
}