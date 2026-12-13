package com.pedacinhodemaria.modules.order.service;

import com.pedacinhodemaria.shared.exception.WhatsAppMessageRejectedException;
import com.pedacinhodemaria.shared.exception.WhatsAppResultUnknownException;
import com.pedacinhodemaria.testsupport.logging.LogCapture;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Logs do envio para a Cloud API sem telefone, token, payload, código completo ou wamid, inclusive quando a Meta
 * devolve um corpo hostil. Servidor HTTP local; valores todos fictícios.
 */
class WhatsAppCloudApiMessageSenderLogSafetyTest {

    private static final String SECRET = "app-secret-ficticio-0001-aaaaaaaa";
    private static final String TOKEN = "TOKEN-FICTICIO-0123456789";
    private static final String PHONE = "11987654321";
    private static final String PHONE_E164 = "5511987654321";
    private static final String CODE = "PM-K7R2M9QX";
    private static final String MASKED = "PM-*****9QX";
    private static final String WAMID = "wamid.HBgNNTUxMTk4NzY1NDMyMRUCABIYFDNBRkFLRUZBS0VGQUtFRkFLRQA=";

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

    private static WhatsAppCloudApiMessageSender sender(String url, long readMs, String appSecret) {
        return new WhatsAppCloudApiMessageSender(url, "12345", TOKEN, "pedido_pronto_retirada", "pt_BR", 1000, readMs,
                appSecret);
    }

    private static void reply(HttpExchange exchange, int status, String body) throws IOException {
        exchange.getRequestBody().readAllBytes();
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static void assertLogsAreSafe(LogCapture capture) {
        capture.assertNoneContain(CODE, PHONE, PHONE_E164, TOKEN, SECRET, WAMID, "Maria", "customer_name", "Bearer",
                "127.0.0.1", "\r", "\n", "\u001b");
        capture.assertNoThrowable();
    }

    @Test
    void anAcceptedMessageLogsTheMaskedOrderAndTheReferenceNotTheId() throws IOException {
        String url = start(exchange -> reply(exchange, 200, "{\"messages\":[{\"id\":\"" + WAMID + "\"}]}"));
        try (LogCapture capture = LogCapture.of(WhatsAppCloudApiMessageSender.class)) {
            assertThat(sender(url, 2000, SECRET).sendOrderReady(PHONE, "Maria", CODE)).isEqualTo(WAMID);

            assertThat(capture.messages()).singleElement().asString().startsWith("WHATSAPP_ACCEPTED_BY_API ")
                    .contains("order=" + MASKED).contains("mref=" + WhatsAppLogFields.fromAppSecret(SECRET).messageRef(WAMID))
                    .contains("status=200").contains("template=pedido_pronto_retirada");
            assertLogsAreSafe(capture);
        }
    }

    @Test
    void aRejectionWithAHostileTraceIdAndMessageLogsNeitherOfThem() throws IOException {
        String body = "{\"error\":{\"message\":\"(#131026) destinatário " + PHONE_E164 + " Maria\",\"code\":131026,"
                + "\"fbtrace_id\":\"abc\\r\\nWHATSAPP_ACCEPTED_BY_API order=FAKE\\u001b[31m\"}}";
        String url = start(exchange -> reply(exchange, 400, body));
        try (LogCapture capture = LogCapture.of(WhatsAppCloudApiMessageSender.class)) {
            assertThatThrownBy(() -> sender(url, 2000, SECRET).sendOrderReady(PHONE, "Maria", CODE))
                    .isInstanceOf(WhatsAppMessageRejectedException.class);

            assertThat(capture.messages()).singleElement().asString().startsWith("WHATSAPP_REJECTED_BY_API ")
                    .contains("order=" + MASKED).contains("code=131026").contains("category=RECIPIENT")
                    .contains("trace=" + WhatsAppLogFields.INVALID);
            assertLogsAreSafe(capture);
        }
    }

    @Test
    void aSafeTraceIdIsKeptForMetaSupport() throws IOException {
        String url = start(exchange -> reply(exchange, 400,
                "{\"error\":{\"code\":131026,\"fbtrace_id\":\"AbC_123-xyz\"}}"));
        try (LogCapture capture = LogCapture.of(WhatsAppCloudApiMessageSender.class)) {
            assertThatThrownBy(() -> sender(url, 2000, SECRET).sendOrderReady(PHONE, "Maria", CODE))
                    .isInstanceOf(WhatsAppMessageRejectedException.class);

            assertThat(capture.messages()).singleElement().asString().contains("trace=AbC_123-xyz");
        }
    }

    @Test
    void anUnknownResultLogsOnlyTheReasonAndTheMaskedOrder() throws IOException {
        String url = start(exchange -> reply(exchange, 500, "{\"error\":{\"message\":\"falha " + PHONE_E164 + "\"}}"));
        try (LogCapture capture = LogCapture.of(WhatsAppCloudApiMessageSender.class)) {
            assertThatThrownBy(() -> sender(url, 2000, SECRET).sendOrderReady(PHONE, "Maria", CODE))
                    .isInstanceOf(WhatsAppResultUnknownException.class);

            assertThat(capture.messages()).singleElement().asString().startsWith("WHATSAPP_RESULT_UNKNOWN ")
                    .contains("order=" + MASKED).contains("reason=HTTP_500");
            assertLogsAreSafe(capture);
        }
    }

    @Test
    void aTimeoutLogsTheErrorTypeWithoutTheExceptionMessageThatCarriesTheUrl() throws IOException {
        String url = start(exchange -> {
            try {
                Thread.sleep(2_000);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            reply(exchange, 200, "{\"messages\":[{\"id\":\"" + WAMID + "\"}]}");
        });
        try (LogCapture capture = LogCapture.of(WhatsAppCloudApiMessageSender.class)) {
            assertThatThrownBy(() -> sender(url, 300, SECRET).sendOrderReady(PHONE, "Maria", CODE))
                    .isInstanceOf(WhatsAppResultUnknownException.class);

            assertThat(capture.messages()).singleElement().asString().startsWith("WHATSAPP_RESULT_UNKNOWN ")
                    .contains("order=" + MASKED).contains("reason=TIMEOUT").contains("errorType=HttpTimeoutException");
            assertLogsAreSafe(capture);
        }
    }

    @Test
    void thePreviousConstructorKeepsWorkingWithoutCorrelation() throws IOException {
        String url = start(exchange -> reply(exchange, 200, "{\"messages\":[{\"id\":\"" + WAMID + "\"}]}"));
        try (LogCapture capture = LogCapture.of(WhatsAppCloudApiMessageSender.class)) {
            new WhatsAppCloudApiMessageSender(url, "12345", TOKEN, "pedido_pronto_retirada", "pt_BR", 1000, 2000)
                    .sendOrderReady(PHONE, "Maria", CODE);

            assertThat(capture.messages()).singleElement().asString().contains("mref=" + WhatsAppLogFields.UNAVAILABLE);
            assertLogsAreSafe(capture);
        }
    }
}
