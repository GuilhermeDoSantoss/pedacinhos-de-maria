package com.pedacinhodemaria.modules.order.webhook;

import com.fasterxml.jackson.databind.JsonNode;
import com.pedacinhodemaria.modules.order.domain.WhatsAppDeliveryStatus;
import com.pedacinhodemaria.modules.order.service.OrderCodeGenerator;
import com.pedacinhodemaria.modules.order.service.WhatsAppPhoneKey;
import com.pedacinhodemaria.modules.order.webhook.ParsedWebhook.StatusEvent;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Extrai de um payload já autenticado (assinatura conferida antes) só os status de mensagens e os pedidos de parar.
 * Nunca lança exceção: qualquer campo ausente ou de tipo inesperado faz o evento ser contado como ignorado.
 *
 * Um evento de status só vale se trouxer o id da mensagem, um status conhecido (sent, delivered, read, failed) e o
 * código do pedido em biz_opaque_callback_data (que o restaurante enviou junto com a mensagem): sem o código não há
 * como localizar o registro com segurança, então o evento não é associado a nada.
 */
public final class WhatsAppWebhookParser {

    private WhatsAppWebhookParser() {
    }

    public static ParsedWebhook parse(JsonNode root) {
        List<StatusEvent> statuses = new ArrayList<>();
        Set<String> optOutKeys = new LinkedHashSet<>();
        int unmappable = 0;
        int ignored = 0;

        if (!"whatsapp_business_account".equals(root.path("object").asText(""))) {
            return new ParsedWebhook(List.of(), List.of(), 0, 1);
        }
        for (JsonNode entry : iterable(root.path("entry"))) {
            for (JsonNode change : iterable(entry.path("changes"))) {
                if (!"messages".equals(change.path("field").asText(""))) {
                    ignored++;
                    continue;
                }
                JsonNode value = change.path("value");

                for (JsonNode status : iterable(value.path("statuses"))) {
                    Optional<StatusEvent> event = parseStatus(status);
                    if (event.isPresent()) {
                        statuses.add(event.get());
                    } else {
                        ignored++;
                    }
                }
                for (JsonNode message : iterable(value.path("messages"))) {
                    if (!"text".equals(message.path("type").asText(""))
                            || !WhatsAppOptOutKeywords.isOptOut(message.path("text").path("body").asText(null))) {
                        ignored++;
                        continue;
                    }
                    String key = WhatsAppPhoneKey.fromWaId(message.path("from").asText(null));
                    if (key == null) {
                        unmappable++;
                    } else {
                        optOutKeys.add(key);
                    }
                }
            }
        }
        return new ParsedWebhook(List.copyOf(statuses), List.copyOf(optOutKeys), unmappable, ignored);
    }

    private static Optional<StatusEvent> parseStatus(JsonNode status) {
        String id = status.path("id").asText("");
        Optional<WhatsAppDeliveryStatus> kind = WhatsAppDeliveryStatus.fromProvider(status.path("status").asText(null));
        String orderCode = status.path("biz_opaque_callback_data").asText("");
        if (id.isBlank() || kind.isEmpty() || !OrderCodeGenerator.isWellFormedLookupCode(orderCode)) {
            return Optional.empty();
        }
        JsonNode code = status.path("errors").path(0).path("code");
        String errorCode = code.isIntegralNumber() ? String.valueOf(code.asLong()) : null;
        return Optional.of(new StatusEvent(id, kind.get(), orderCode, parseTimestamp(status.path("timestamp")), errorCode));
    }

    /** timestamp da Meta: segundos desde 1970, como texto ou número. Ausente ou inválido vira nulo. */
    private static Instant parseTimestamp(JsonNode node) {
        try {
            if (node.isIntegralNumber()) {
                return Instant.ofEpochSecond(node.asLong());
            }
            if (node.isTextual()) {
                return Instant.ofEpochSecond(Long.parseLong(node.asText().trim()));
            }
        } catch (RuntimeException ex) {
            // valor fora do intervalo ou ilegível
        }
        return null;
    }

    private static Iterable<JsonNode> iterable(JsonNode node) {
        return node.isArray() ? node : List.<JsonNode>of();
    }
}
