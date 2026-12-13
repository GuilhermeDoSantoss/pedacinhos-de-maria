package com.pedacinhodemaria.modules.order.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pedacinhodemaria.shared.exception.WhatsAppMessageRejectedException;
import com.pedacinhodemaria.shared.exception.WhatsAppMessageRejectedException.Category;
import com.pedacinhodemaria.shared.exception.WhatsAppResultUnknownException;

import java.util.Map;
import java.util.Set;

/**
 * Traduz a resposta HTTP da WhatsApp Cloud API em um de três desfechos:
 * <ul>
 *   <li>aceita: 2xx com messages[0].id, devolve esse id (aceita não é entregue);</li>
 *   <li>recusada: a mensagem NÃO foi aceita, lança WhatsAppMessageRejectedException com a categoria do erro;</li>
 *   <li>indeterminada: pode ter sido processada, lança WhatsAppResultUnknownException (nunca é repetida sozinha).</li>
 * </ul>
 *
 * A Meta recomenda basear o tratamento de erro no campo error.code, e não no status HTTP (alguns erros
 * definitivos voltam como 500). Por isso um código conhecido da tabela oficial decide primeiro; sem código
 * conhecido valem as regras por status: 4xx recusada, qualquer outro indeterminado.
 * Tabela: developers.facebook.com/documentation/business-messaging/whatsapp/support/error-codes
 *
 * Sem dependência de Spring e sem efeitos colaterais: o corpo nunca é logado aqui.
 */
final class WhatsAppCloudApiResponseInterpreter {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int MAX_BODY_CHARS = 64 * 1024;

    /** Erros em que a Meta informa que a mensagem não foi enviada. */
    private static final Map<Integer, Category> DEFINITIVE = Map.ofEntries(
            // autorização, integridade da conta, número de envio e cobrança
            Map.entry(0, Category.CONFIGURATION), Map.entry(3, Category.CONFIGURATION),
            Map.entry(10, Category.CONFIGURATION), Map.entry(190, Category.CONFIGURATION),
            Map.entry(131005, Category.CONFIGURATION), Map.entry(368, Category.CONFIGURATION),
            Map.entry(130497, Category.CONFIGURATION), Map.entry(131031, Category.CONFIGURATION),
            Map.entry(131037, Category.CONFIGURATION), Map.entry(131042, Category.CONFIGURATION),
            Map.entry(131045, Category.CONFIGURATION),
            // limites de envio e de vazão
            Map.entry(4, Category.THROTTLED), Map.entry(80007, Category.THROTTLED),
            Map.entry(130429, Category.THROTTLED), Map.entry(131048, Category.THROTTLED),
            Map.entry(131056, Category.THROTTLED),
            // template (131047 significa que a Meta recebeu algo que não é template fora da janela de 24 h)
            Map.entry(131047, Category.TEMPLATE), Map.entry(132000, Category.TEMPLATE),
            Map.entry(132001, Category.TEMPLATE), Map.entry(132005, Category.TEMPLATE),
            Map.entry(132007, Category.TEMPLATE), Map.entry(132012, Category.TEMPLATE),
            Map.entry(132015, Category.TEMPLATE), Map.entry(132016, Category.TEMPLATE),
            // destinatário
            Map.entry(131021, Category.RECIPIENT), Map.entry(131026, Category.RECIPIENT),
            // requisição inválida e outros
            Map.entry(33, Category.OTHER), Map.entry(100, Category.OTHER), Map.entry(131008, Category.OTHER),
            Map.entry(131009, Category.OTHER), Map.entry(131049, Category.OTHER), Map.entry(131051, Category.OTHER),
            Map.entry(131053, Category.OTHER), Map.entry(131063, Category.OTHER), Map.entry(135000, Category.OTHER));

    /** Falhas genéricas ou de serviço: a Meta pode ou não ter processado a requisição. */
    private static final Set<Integer> AMBIGUOUS = Set.of(1, 2, 131000, 131016, 131057, 133004);

    private WhatsAppCloudApiResponseInterpreter() {
    }

    static String interpret(int httpStatus, String body) {
        if (httpStatus >= 200 && httpStatus < 300) {
            String messageId = extractMessageId(body);
            if (messageId == null) {
                throw new WhatsAppResultUnknownException("HTTP_" + httpStatus + "_WITHOUT_MESSAGE_ID", false);
            }
            return messageId;
        }

        Integer code = errorCodeNumber(body);
        if (code != null) {
            Category category = categoryOf(code);
            if (category != null) {
                throw new WhatsAppMessageRejectedException(String.valueOf(code), category);
            }
            if (AMBIGUOUS.contains(code)) {
                throw new WhatsAppResultUnknownException("PROVIDER_" + code, false);
            }
        }
        if (httpStatus >= 400 && httpStatus < 500) {
            throw new WhatsAppMessageRejectedException(errorCode(httpStatus, body), Category.OTHER);
        }
        throw new WhatsAppResultUnknownException("HTTP_" + httpStatus, false);
    }

    /** Categoria de um código definitivo da tabela oficial, ou null se o código não é conhecido/definitivo. */
    static Category categoryOf(int code) {
        if (code >= 200 && code <= 299) {
            return Category.CONFIGURATION; // permissão de API não concedida ou removida
        }
        return DEFINITIVE.get(code);
    }

    /** Código de erro da Meta (error.code) quando existir; senão o status HTTP. Nunca o texto do erro. */
    static String errorCode(int httpStatus, String body) {
        Integer code = errorCodeNumber(body);
        return code != null ? String.valueOf(code) : "HTTP_" + httpStatus;
    }

    /** error.fbtrace_id, útil para suporte da Meta; nulo se ausente. */
    static String traceId(String body) {
        JsonNode trace = parse(body).path("error").path("fbtrace_id");
        return trace.isTextual() ? trace.asText() : null;
    }

    private static Integer errorCodeNumber(String body) {
        JsonNode code = parse(body).path("error").path("code");
        return code.isIntegralNumber() && code.canConvertToInt() ? code.asInt() : null;
    }

    private static String extractMessageId(String body) {
        JsonNode id = parse(body).path("messages").path(0).path("id");
        return id.isTextual() && !id.asText().isBlank() ? id.asText() : null;
    }

    private static JsonNode parse(String body) {
        if (body == null || body.isBlank() || body.length() > MAX_BODY_CHARS) {
            return MAPPER.missingNode();
        }
        try {
            return MAPPER.readTree(body);
        } catch (Exception ex) {
            return MAPPER.missingNode();
        }
    }
}
