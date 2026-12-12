package com.pedacinhodemaria.modules.order.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pedacinhodemaria.shared.exception.WhatsAppMessageRejectedException;
import com.pedacinhodemaria.shared.exception.WhatsAppResultUnknownException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

import static com.pedacinhodemaria.modules.order.service.WhatsAppLogFields.errorType;
import static com.pedacinhodemaria.modules.order.service.WhatsAppLogFields.order;
import static com.pedacinhodemaria.modules.order.service.WhatsAppLogFields.trace;

/**
 * Adapter do port WhatsAppMessageSender para a WhatsApp Cloud API (Meta), via cliente HTTP do JDK (sem SDK).
 * Só existe quando app.whatsapp.enabled=true; do contrário vale DisabledWhatsAppMessageSender.
 *
 * Envia o template de utilidade "pedido pronto" (o restaurante inicia a conversa, então texto livre não é
 * aceito pela Meta). Propriedades (em produção, por variável de ambiente; nunca no repositório):
 *
 *   app.whatsapp.enabled            true para ligar o envio (padrão: desligado)
 *   app.whatsapp.api-url            padrão https://graph.facebook.com/v25.0
 *   app.whatsapp.phone-number-id    Phone Number ID do número de envio (somente dígitos)
 *   app.whatsapp.access-token       token do usuário de sistema com permissão whatsapp_business_messaging
 *   app.whatsapp.template-name      padrão pedido_pronto_retirada
 *   app.whatsapp.template-language  padrão pt_BR
 *   app.whatsapp.connect-timeout-ms (padrão 5000)  /  app.whatsapp.read-timeout-ms (padrão 10000)
 *
 * Garantias: toda chamada tem limite de tempo; nenhum redirecionamento é seguido; o resultado nunca é
 * engolido (aceita devolve o id da mensagem; recusa e indeterminado viram exceção); token, corpo da resposta,
 * telefone completo e URL nunca vão para o log. "Aceita" significa que a API recebeu o pedido de envio;
 * entrega e leitura só chegam pelo webhook de status da Meta.
 */
@Component
@ConditionalOnProperty(prefix = "app.whatsapp", name = "enabled", havingValue = "true")
public class WhatsAppCloudApiMessageSender implements WhatsAppMessageSender {

    private static final Logger log = LoggerFactory.getLogger(WhatsAppCloudApiMessageSender.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    static final String DEFAULT_CUSTOMER_NAME = "cliente";
    private static final int MAX_NAME_LENGTH = 60;
    private static final Set<String> LOOPBACK_HOSTS = Set.of("localhost", "127.0.0.1", "[::1]");
    private static final Pattern PHONE_NUMBER_ID = Pattern.compile("\\d{5,30}");
    private static final Pattern TEMPLATE_NAME = Pattern.compile("[a-z0-9_]{1,512}");
    private static final Pattern TEMPLATE_LANGUAGE = Pattern.compile("[a-z]{2,3}(_[A-Z]{2})?");

    private final HttpClient httpClient;
    private final URI messagesUri;
    private final String accessToken;
    private final String templateName;
    private final String templateLanguage;
    private final Duration responseTimeout;
    private final WhatsAppLogFields logFields;

    /** Sem app secret: os logs não correlacionam mensagens (mref=unavailable). */
    public WhatsAppCloudApiMessageSender(String apiUrl, String phoneNumberId, String accessToken, String templateName,
                                         String templateLanguage, long connectTimeoutMs, long readTimeoutMs) {
        this(apiUrl, phoneNumberId, accessToken, templateName, templateLanguage, connectTimeoutMs, readTimeoutMs, null);
    }

    /** @param appSecret o mesmo app secret do webhook, para que envio e webhook registrem a mesma mref */
    @Autowired
    public WhatsAppCloudApiMessageSender(
            @Value("${app.whatsapp.api-url:https://graph.facebook.com/v25.0}") String apiUrl,
            @Value("${app.whatsapp.phone-number-id}") String phoneNumberId,
            @Value("${app.whatsapp.access-token}") String accessToken,
            @Value("${app.whatsapp.template-name:pedido_pronto_retirada}") String templateName,
            @Value("${app.whatsapp.template-language:pt_BR}") String templateLanguage,
            @Value("${app.whatsapp.connect-timeout-ms:5000}") long connectTimeoutMs,
            @Value("${app.whatsapp.read-timeout-ms:10000}") long readTimeoutMs,
            @Value("${app.whatsapp.app-secret:}") String appSecret
    ) {
        if (connectTimeoutMs <= 0 || readTimeoutMs <= 0) {
            throw new IllegalArgumentException("Os timeouts do WhatsApp devem ser maiores que zero");
        }
        // Configuração inválida derruba a subida da aplicação (fail-closed). Os valores nunca entram na mensagem.
        require(phoneNumberId != null && PHONE_NUMBER_ID.matcher(phoneNumberId).matches(),
                "app.whatsapp.phone-number-id deve conter só dígitos");
        require(accessToken != null && !accessToken.isBlank() && accessToken.strip().equals(accessToken)
                && accessToken.chars().noneMatch(Character::isWhitespace), "app.whatsapp.access-token ausente ou inválido");
        require(templateName != null && TEMPLATE_NAME.matcher(templateName).matches(),
                "app.whatsapp.template-name deve ter só minúsculas, dígitos e sublinhado");
        require(templateLanguage != null && TEMPLATE_LANGUAGE.matcher(templateLanguage).matches(),
                "app.whatsapp.template-language deve seguir o formato pt_BR");

        this.messagesUri = URI.create("%s/%s/messages".formatted(requireSafeBaseUrl(apiUrl), phoneNumberId));
        this.accessToken = accessToken;
        this.templateName = templateName;
        this.templateLanguage = templateLanguage;
        this.responseTimeout = Duration.ofMillis(readTimeoutMs);
        this.logFields = WhatsAppLogFields.fromAppSecret(appSecret);
        this.httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofMillis(connectTimeoutMs))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @Override
    public String sendOrderReady(String phoneNumber, String customerName, String orderCode) {
        String body = buildPayload(toE164(phoneNumber), customerName, orderCode, templateName, templateLanguage);
        HttpRequest request = HttpRequest.newBuilder(messagesUri)
                .timeout(responseTimeout)
                .header("Authorization", "Bearer " + accessToken)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();

        HttpResponse<String> response = execute(request, orderCode);

        int status = response.statusCode();
        try {
            String messageId = WhatsAppCloudApiResponseInterpreter.interpret(status, response.body());
            log.info("WHATSAPP_ACCEPTED_BY_API order={} status={} mref={} template={}",
                    order(orderCode), status, logFields.messageRef(messageId), templateName);
            return messageId;
        } catch (WhatsAppMessageRejectedException ex) {
            log.warn("WHATSAPP_REJECTED_BY_API order={} status={} code={} category={} trace={}", order(orderCode), status,
                    trace(ex.getProviderCode()), ex.getCategory(),
                    trace(WhatsAppCloudApiResponseInterpreter.traceId(response.body())));
            throw ex;
        } catch (WhatsAppResultUnknownException ex) {
            log.error("WHATSAPP_RESULT_UNKNOWN order={} reason={}", order(orderCode), trace(ex.getReason()));
            throw ex;
        }
    }

    /**
     * Corpo do envio do template de utilidade, com parâmetros nomeados (customer_name, order_code) e o código
     * do pedido também em biz_opaque_callback_data: a Meta o devolve nos webhooks de status, o que permite
     * correlacionar o evento mesmo que ele chegue antes de o id da mensagem ser gravado.
     */
    static String buildPayload(String to, String customerName, String orderCode, String templateName, String language) {
        if (!OrderCodeGenerator.isWellFormedLookupCode(orderCode)) {
            throw new IllegalArgumentException("Código de pedido fora do formato esperado");
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("messaging_product", "whatsapp");
        root.put("recipient_type", "individual");
        root.put("to", to);
        root.put("type", "template");
        root.put("biz_opaque_callback_data", orderCode);
        root.put("template", Map.of(
                "name", templateName,
                "language", Map.of("code", language),
                "components", List.of(Map.of(
                        "type", "body",
                        "parameters", List.of(
                                namedTextParameter("customer_name", sanitizeParameter(customerName, DEFAULT_CUSTOMER_NAME)),
                                namedTextParameter("order_code", orderCode))))));
        try {
            return MAPPER.writeValueAsString(root);
        } catch (Exception ex) {
            throw new IllegalStateException("Falha ao montar o corpo da mensagem de WhatsApp", ex);
        }
    }

    private static Map<String, Object> namedTextParameter(String name, String value) {
        Map<String, Object> parameter = new LinkedHashMap<>();
        parameter.put("type", "text");
        parameter.put("parameter_name", name);
        parameter.put("text", value);
        return parameter;
    }

    /**
     * Valor de parâmetro de template: sem quebras de linha, tabulações nem sequências de espaços (a Meta
     * rejeita esses formatos em parâmetros), sem espaços nas pontas e com tamanho limitado.
     */
    static String sanitizeParameter(String value, String fallback) {
        String cleaned = value == null ? "" : value.replaceAll("[\\p{Cntrl}\\s]+", " ").strip();
        if (cleaned.isEmpty()) {
            return fallback;
        }
        return cleaned.length() > MAX_NAME_LENGTH ? cleaned.substring(0, MAX_NAME_LENGTH).strip() : cleaned;
    }

    /** Envio com limite total de tempo (inclui a leitura do corpo, que o timeout do request não cobre). */
    private HttpResponse<String> execute(HttpRequest request, String orderCode) {
        CompletableFuture<HttpResponse<String>> future =
                httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        try {
            return future.get(responseTimeout.toMillis() + 1_000, TimeUnit.MILLISECONDS);
        } catch (TimeoutException ex) {
            future.cancel(true);
            log.error("WHATSAPP_RESULT_UNKNOWN order={} reason=TIMEOUT", order(orderCode));
            throw new WhatsAppResultUnknownException("TIMEOUT", true);
        } catch (InterruptedException ex) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            log.error("WHATSAPP_RESULT_UNKNOWN order={} reason=INTERRUPTED", order(orderCode));
            throw new WhatsAppResultUnknownException("INTERRUPTED", false);
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause() == null ? ex : ex.getCause();
            boolean timeout = cause instanceof HttpTimeoutException;
            String reason = timeout ? "TIMEOUT" : cause instanceof IOException ? "IO_ERROR" : "CLIENT_ERROR";
            // só o tipo do erro: a mensagem da exceção carrega a URL da chamada
            log.error("WHATSAPP_RESULT_UNKNOWN order={} reason={} errorType={}", order(orderCode), reason, errorType(cause));
            throw new WhatsAppResultUnknownException(reason, timeout);
        }
    }

    /**
     * Os números são gravados só com dígitos e SEM código do país (10 ou 11 dígitos, ver
     * PhoneNumberNormalizer), então o +55 é sempre acrescentado, com o sinal de +: sem ele a Meta
     * prefixaria o código do país do número de envio (risco de mensagem para o número errado). Não se
     * infere um DDI pelo prefixo: "55" também é DDD válido (RS). Entradas de 12 ou 13 dígitos que já
     * começam com 55 são aceitas como já internacionais.
     */
    static String toE164(String phoneNumber) {
        String digits = phoneNumber == null ? "" : phoneNumber.replaceAll("\\D", "");
        if (digits.length() == 10 || digits.length() == 11) {
            return "+55" + digits;
        }
        if ((digits.length() == 12 || digits.length() == 13) && digits.startsWith("55")) {
            return "+" + digits;
        }
        throw new IllegalArgumentException("Telefone fora do formato esperado");
    }

    /** A credencial só trafega por https; http é aceito apenas para loopback (testes com servidor local). */
    private static String requireSafeBaseUrl(String apiUrl) {
        URI uri;
        try {
            uri = URI.create(apiUrl == null ? "" : apiUrl.strip());
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("app.whatsapp.api-url inválida");
        }
        boolean https = "https".equalsIgnoreCase(uri.getScheme());
        boolean loopbackHttp = "http".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                && LOOPBACK_HOSTS.contains(uri.getHost().toLowerCase());
        require(uri.getHost() != null && (https || loopbackHttp), "app.whatsapp.api-url deve usar https");
        require(uri.getUserInfo() == null && uri.getQuery() == null && uri.getFragment() == null,
                "app.whatsapp.api-url não pode conter credenciais, query ou fragmento");
        String url = uri.toString();
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalArgumentException(message);
        }
    }
}
