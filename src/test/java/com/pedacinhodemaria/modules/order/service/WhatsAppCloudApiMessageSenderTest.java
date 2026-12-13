package com.pedacinhodemaria.modules.order.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pedacinhodemaria.shared.exception.WhatsAppMessageRejectedException;
import com.pedacinhodemaria.shared.exception.WhatsAppResultUnknownException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Servidor HTTP local do JDK no lugar da Meta: nenhuma chamada real, nenhuma mensagem real. Prova o contrato
 * de rede do adapter: o que é enviado (template de utilidade, parâmetros nomeados) e como cada resposta,
 * timeout e falha de conexão é classificada.
 */
class WhatsAppCloudApiMessageSenderTest {

    private static final String TOKEN = "SECRET-TOKEN-123";
    private static final String PHONE = "21999998888";
    private static final String CODE = "PM-K7R2M9QX";

    private HttpServer server;

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    private String start(HttpHandler handler) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", handler);
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/v99.0";
    }

    private WhatsAppCloudApiMessageSender sender(String apiUrl, long connectMs, long readMs) {
        return new WhatsAppCloudApiMessageSender(apiUrl, "12345", TOKEN, "pedido_pronto_retirada", "pt_BR", connectMs, readMs);
    }

    private static void reply(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            exchange.getResponseBody().write(bytes);
        }
        exchange.close();
    }

    // ---------- o que é enviado ----------

    @Test
    void acceptedTemplateReturnsTheIdAndSendsTheExpectedRequest() throws Exception {
        AtomicReference<String> method = new AtomicReference<>();
        AtomicReference<String> path = new AtomicReference<>();
        AtomicReference<String> authorization = new AtomicReference<>();
        AtomicReference<String> contentType = new AtomicReference<>();
        AtomicReference<String> body = new AtomicReference<>();
        String url = start(exchange -> {
            method.set(exchange.getRequestMethod());
            path.set(exchange.getRequestURI().getPath());
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            contentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            reply(exchange, 200, "{\"messages\":[{\"id\":\"wamid.OK1\",\"message_status\":\"accepted\"}]}");
        });

        String id = sender(url, 1000, 2000).sendOrderReady(PHONE, "Maria", CODE);

        assertThat(id).isEqualTo("wamid.OK1");
        assertThat(method.get()).isEqualTo("POST");
        assertThat(path.get()).isEqualTo("/v99.0/12345/messages");
        assertThat(authorization.get()).isEqualTo("Bearer " + TOKEN);
        assertThat(contentType.get()).isEqualTo("application/json");
        JsonNode json = new ObjectMapper().readTree(body.get());
        assertThat(json.path("messaging_product").asText()).isEqualTo("whatsapp");
        assertThat(json.path("recipient_type").asText()).isEqualTo("individual");
        assertThat(json.path("to").asText()).isEqualTo("+5521999998888");
        assertThat(json.path("type").asText()).as("nunca texto livre: fora da janela de 24 h a Meta só aceita template").isEqualTo("template");
        assertThat(json.has("text")).isFalse();
        assertThat(json.path("biz_opaque_callback_data").asText()).isEqualTo(CODE);
        JsonNode template = json.path("template");
        assertThat(template.path("name").asText()).isEqualTo("pedido_pronto_retirada");
        assertThat(template.path("language").path("code").asText()).isEqualTo("pt_BR");
        JsonNode component = template.path("components").get(0);
        assertThat(component.path("type").asText()).isEqualTo("body");
        JsonNode parameters = component.path("parameters");
        assertThat(parameters).hasSize(2);
        assertThat(parameters.get(0).path("type").asText()).isEqualTo("text");
        assertThat(parameters.get(0).path("parameter_name").asText()).isEqualTo("customer_name");
        assertThat(parameters.get(0).path("text").asText()).isEqualTo("Maria");
        assertThat(parameters.get(1).path("parameter_name").asText()).isEqualTo("order_code");
        assertThat(parameters.get(1).path("text").asText()).isEqualTo(CODE);
    }

    @Test
    void theConfiguredTemplateNameAndLanguageAreUsed() throws Exception {
        AtomicReference<String> body = new AtomicReference<>();
        String url = start(exchange -> {
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            reply(exchange, 200, "{\"messages\":[{\"id\":\"wamid.T\"}]}");
        });

        new WhatsAppCloudApiMessageSender(url, "12345", TOKEN, "pedido_pronto_v2", "pt_PT", 1000, 2000)
                .sendOrderReady(PHONE, "Maria", CODE);

        JsonNode template = new ObjectMapper().readTree(body.get()).path("template");
        assertThat(template.path("name").asText()).isEqualTo("pedido_pronto_v2");
        assertThat(template.path("language").path("code").asText()).isEqualTo("pt_PT");
    }

    @Test
    void theCustomerNameIsSanitizedBeforeBecomingATemplateParameter() {
        assertThat(WhatsAppCloudApiMessageSender.sanitizeParameter("  Maria\n\tSilva    Santos ", "cliente")).isEqualTo("Maria Silva Santos");
        assertThat(WhatsAppCloudApiMessageSender.sanitizeParameter("Ana\r\nPaula", "cliente")).isEqualTo("Ana Paula");
        assertThat(WhatsAppCloudApiMessageSender.sanitizeParameter(null, "cliente")).isEqualTo("cliente");
        assertThat(WhatsAppCloudApiMessageSender.sanitizeParameter("   ", "cliente")).isEqualTo("cliente");
        assertThat(WhatsAppCloudApiMessageSender.sanitizeParameter("\n\t", "cliente")).isEqualTo("cliente");
        assertThat(WhatsAppCloudApiMessageSender.sanitizeParameter("x".repeat(200), "cliente")).hasSize(60);
    }

    @Test
    void aBlankCustomerNameFallsBackToANeutralGreetingInThePayload() throws Exception {
        String payload = WhatsAppCloudApiMessageSender.buildPayload("+5521999998888", "  ", CODE, "pedido_pronto_retirada", "pt_BR");

        JsonNode parameters = new ObjectMapper().readTree(payload).path("template").path("components").get(0).path("parameters");
        assertThat(parameters.get(0).path("text").asText()).isEqualTo("cliente");
    }

    @Test
    void anOrderCodeOutsideTheExpectedFormatIsRefusedBeforeAnyRequest() {
        for (String code : new String[]{null, "", "PM ABC", "PM-ABC\n", "../x", "a".repeat(33), "{\"x\":1}"}) {
            assertThatThrownBy(() -> WhatsAppCloudApiMessageSender.buildPayload("+5521999998888", "Maria", code, "t", "pt_BR"))
                    .as("código: " + code).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void thePayloadCarriesNoFreeFormTextAndTheNumberOnlyAsTheRecipient() {
        String payload = WhatsAppCloudApiMessageSender.buildPayload("+5521999998888", "Maria", CODE, "pedido_pronto_retirada", "pt_BR");

        assertThat(payload).doesNotContain("\"text\":{").doesNotContain("\"body\":\"").doesNotContain(TOKEN);
        assertThat(payload.split(PHONE, -1)).as("o telefone aparece uma única vez, no campo to").hasSize(2);
    }

    // ---------- respostas ----------

    @Test
    void providerRejectionIsPropagatedAsRejectedWithItsCategoryAndNeverAsSuccess() throws Exception {
        String url = start(exchange -> reply(exchange, 404,
                "{\"error\":{\"message\":\"(#132001) Template name does not exist\",\"type\":\"OAuthException\",\"code\":132001}}"));

        assertThatThrownBy(() -> sender(url, 1000, 2000).sendOrderReady(PHONE, "Maria", CODE))
                .isInstanceOfSatisfying(WhatsAppMessageRejectedException.class, ex -> {
                    assertThat(ex.getProviderCode()).isEqualTo("132001");
                    assertThat(ex.getCategory()).isEqualTo(WhatsAppMessageRejectedException.Category.TEMPLATE);
                    assertThat(ex.getMessage()).doesNotContain(TOKEN).doesNotContain(PHONE).doesNotContain("132001");
                });
    }

    @Test
    void authenticationFailureIsAConfigurationRejection() throws Exception {
        String url = start(exchange -> reply(exchange, 401, "{\"error\":{\"code\":190}}"));

        assertThatThrownBy(() -> sender(url, 1000, 2000).sendOrderReady(PHONE, "Maria", CODE))
                .isInstanceOfSatisfying(WhatsAppMessageRejectedException.class, ex -> {
                    assertThat(ex.getProviderCode()).isEqualTo("190");
                    assertThat(ex.getCategory()).isEqualTo(WhatsAppMessageRejectedException.Category.CONFIGURATION);
                });
    }

    @Test
    void rateLimitIsAThrottledRejectionNotAnUnknownResult() throws Exception {
        String url = start(exchange -> reply(exchange, 400, "{\"error\":{\"code\":130429}}"));

        assertThatThrownBy(() -> sender(url, 1000, 2000).sendOrderReady(PHONE, "Maria", CODE))
                .isInstanceOfSatisfying(WhatsAppMessageRejectedException.class,
                        ex -> assertThat(ex.getCategory()).isEqualTo(WhatsAppMessageRejectedException.Category.THROTTLED));
    }

    @Test
    void serverErrorWithoutAKnownCodeIsIndeterminateWithBadGateway() throws Exception {
        String url = start(exchange -> reply(exchange, 503, "{}"));

        assertThatThrownBy(() -> sender(url, 1000, 2000).sendOrderReady(PHONE, "Maria", CODE))
                .isInstanceOfSatisfying(WhatsAppResultUnknownException.class, ex -> {
                    assertThat(ex.getReason()).isEqualTo("HTTP_503");
                    assertThat(ex.getHttpStatus().value()).isEqualTo(502);
                });
    }

    @Test
    void successWithUnexpectedBodyIsNotReportedAsAccepted() throws Exception {
        String url = start(exchange -> reply(exchange, 200, "<html>proxy page</html>"));

        assertThatThrownBy(() -> sender(url, 1000, 2000).sendOrderReady(PHONE, "Maria", CODE))
                .isInstanceOfSatisfying(WhatsAppResultUnknownException.class,
                        ex -> assertThat(ex.getReason()).isEqualTo("HTTP_200_WITHOUT_MESSAGE_ID"));
    }

    @Test
    void emptySuccessBodyIsNotReportedAsAccepted() throws Exception {
        String url = start(exchange -> reply(exchange, 200, ""));

        assertThatThrownBy(() -> sender(url, 1000, 2000).sendOrderReady(PHONE, "Maria", CODE))
                .isInstanceOf(WhatsAppResultUnknownException.class);
    }

    @Test
    void slowProviderEndsInTimeoutWithGatewayTimeoutAndIsNeverRetriedBlindly() throws Exception {
        java.util.concurrent.atomic.AtomicInteger requests = new java.util.concurrent.atomic.AtomicInteger();
        String url = start(exchange -> {
            requests.incrementAndGet();
            try {
                Thread.sleep(4_000);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });

        long start = System.nanoTime();
        assertThatThrownBy(() -> sender(url, 1000, 500).sendOrderReady(PHONE, "Maria", CODE))
                .isInstanceOfSatisfying(WhatsAppResultUnknownException.class, ex -> {
                    assertThat(ex.getReason()).isEqualTo("TIMEOUT");
                    assertThat(ex.getHttpStatus().value()).isEqualTo(504);
                });
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(3));
        assertThat(requests.get()).as("um único pedido ao provedor, sem retry cego").isEqualTo(1);
    }

    @Test
    void unreachableProviderIsIndeterminateAndDoesNotLeakTheUrlOrToken() throws Exception {
        String url = start(exchange -> reply(exchange, 200, "{}"));
        server.stop(0);

        assertThatThrownBy(() -> sender(url, 1000, 2000).sendOrderReady(PHONE, "Maria", CODE))
                .isInstanceOfSatisfying(WhatsAppResultUnknownException.class, ex -> {
                    assertThat(ex.getReason()).isIn("IO_ERROR", "TIMEOUT");
                    assertThat(ex.getMessage()).doesNotContain(TOKEN).doesNotContain("127.0.0.1").doesNotContain(PHONE);
                });
    }

    @Test
    void redirectsAreNotFollowed() throws Exception {
        AtomicReference<Boolean> followed = new AtomicReference<>(false);
        String url = start(exchange -> {
            if (exchange.getRequestURI().getPath().startsWith("/elsewhere")) {
                followed.set(true);
                reply(exchange, 200, "{\"messages\":[{\"id\":\"wamid.X\"}]}");
                return;
            }
            exchange.getResponseHeaders().add("Location", "/elsewhere");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });

        assertThatThrownBy(() -> sender(url, 1000, 2000).sendOrderReady(PHONE, "Maria", CODE))
                .isInstanceOfSatisfying(WhatsAppResultUnknownException.class,
                        ex -> assertThat(ex.getReason()).isEqualTo("HTTP_302"));
        assertThat(followed.get()).isFalse();
    }

    @Test
    void trailingSlashOnTheApiUrlIsTolerated() throws Exception {
        AtomicReference<String> path = new AtomicReference<>();
        String url = start(exchange -> {
            path.set(exchange.getRequestURI().getPath());
            reply(exchange, 200, "{\"messages\":[{\"id\":\"wamid.S\"}]}");
        });

        sender(url + "/", 1000, 2000).sendOrderReady(PHONE, "Maria", CODE);

        assertThat(path.get()).isEqualTo("/v99.0/12345/messages");
    }

    // ---------- configuração: falha fechada, sem vazar valores ----------

    @Test
    void timeoutsMustBePositive() {
        assertThatThrownBy(() -> sender("http://localhost/v1", 0, 1000)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> sender("http://localhost/v1", 1000, -1)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theCredentialOnlyTravelsOverHttpsExceptForLoopback() {
        assertThat(sender("https://graph.facebook.com/v25.0", 1000, 1000)).isNotNull();
        assertThat(sender("http://localhost:8089/v1", 1000, 1000)).isNotNull();
        for (String bad : new String[]{"http://graph.facebook.com/v25.0", "ftp://graph.facebook.com", "graph.facebook.com",
                "", "https://user:pass@graph.facebook.com/v25.0", "https://graph.facebook.com/v25.0?x=1", "https://graph.facebook.com/v25.0#f"}) {
            assertThatThrownBy(() -> sender(bad, 1000, 1000)).as(bad).isInstanceOf(IllegalArgumentException.class)
                    .hasMessageNotContaining("pass");
        }
    }

    @Test
    void invalidProviderSettingsStopTheApplicationWithoutRevealingTheValues() {
        String secret = "EAAJBsupersecret";
        assertThatThrownBy(() -> new WhatsAppCloudApiMessageSender("https://graph.facebook.com/v25.0", "abc", secret, "t", "pt_BR", 1000, 1000))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("phone-number-id").hasMessageNotContaining("abc");
        for (String token : new String[]{null, "", "   ", " tok", "tok ", "to ken"}) {
            assertThatThrownBy(() -> new WhatsAppCloudApiMessageSender("https://graph.facebook.com/v25.0", "12345", token, "t", "pt_BR", 1000, 1000))
                    .as("token: '" + token + "'").isInstanceOf(IllegalArgumentException.class).hasMessageContaining("access-token");
        }
        assertThatThrownBy(() -> new WhatsAppCloudApiMessageSender("https://graph.facebook.com/v25.0", "12345", secret, "Pedido Pronto", "pt_BR", 1000, 1000))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("template-name").hasMessageNotContaining(secret);
        assertThatThrownBy(() -> new WhatsAppCloudApiMessageSender("https://graph.facebook.com/v25.0", "12345", secret, "t", "pt-br", 1000, 1000))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("template-language").hasMessageNotContaining(secret);
    }

    // ---------- telefone ----------

    @Test
    void brazilianNumbersAlwaysGetTheCountryCodeEvenWhenTheAreaCodeIs55() {
        assertThat(WhatsAppCloudApiMessageSender.toE164("21999998888")).isEqualTo("+5521999998888");
        assertThat(WhatsAppCloudApiMessageSender.toE164("(21) 99999-8888")).isEqualTo("+5521999998888");
        assertThat(WhatsAppCloudApiMessageSender.toE164("2133334444")).isEqualTo("+552133334444");
        // DDD 55 (RS): não pode ser confundido com o código do país
        assertThat(WhatsAppCloudApiMessageSender.toE164("55999998888")).isEqualTo("+5555999998888");
        assertThat(WhatsAppCloudApiMessageSender.toE164("5599998888")).isEqualTo("+555599998888");
        // já internacional
        assertThat(WhatsAppCloudApiMessageSender.toE164("5521999998888")).isEqualTo("+5521999998888");
    }

    @Test
    void numbersOutsideTheExpectedFormatAreRefused() {
        assertThatThrownBy(() -> WhatsAppCloudApiMessageSender.toE164(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> WhatsAppCloudApiMessageSender.toE164("")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> WhatsAppCloudApiMessageSender.toE164("123")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> WhatsAppCloudApiMessageSender.toE164("1234567890123456")).isInstanceOf(IllegalArgumentException.class);
    }
}
