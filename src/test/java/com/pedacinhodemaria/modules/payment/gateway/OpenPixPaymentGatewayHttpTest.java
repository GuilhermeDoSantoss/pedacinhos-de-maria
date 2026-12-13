package com.pedacinhodemaria.modules.payment.gateway;

import com.pedacinhodemaria.modules.payment.domain.PaymentEventType;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * O adapter montado como em produção (cliente HTTP real, com os timeouts configurados) contra um servidor HTTP
 * local que faz o papel da OpenPix: confere o que realmente trafega e que um provedor mudo não prende a thread.
 */
class OpenPixPaymentGatewayHttpTest {

    private static final String APP_ID = "app-id-ficticio-http";
    private static final String PAYMENT_ID = "7f1c2d3e-0000-4000-8000-00000000abcd";
    private static final String BR_CODE =
            "00020101021226810014br.gov.bcb.pix2559qr.ficticio.example/pix/ficticio5204000053039865802BR"
                    + "5917Pedacinho Ficticio6009Sao Paulo62070503***6304ABCD";

    private record Seen(String method, String target, String authorization, String body) {
    }

    private final List<Seen> seen = new CopyOnWriteArrayList<>();
    private HttpServer server;
    private volatile String chargeStatus = "ACTIVE";
    private volatile boolean silent;
    private volatile boolean redirecting;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        seen.add(new Seen(exchange.getRequestMethod(), exchange.getRequestURI().toString(),
                exchange.getRequestHeaders().getFirst("Authorization"), body));
        if (redirecting && !exchange.getRequestURI().getPath().startsWith("/outro-destino")) {
            exchange.getResponseHeaders().add("Location", "/outro-destino");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
            return;
        }
        if (silent) {
            try {
                Thread.sleep(10_000);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            exchange.close();
            return;
        }
        String response = "DELETE".equals(exchange.getRequestMethod())
                ? "{\"status\":\"OK\",\"id\":\"" + PAYMENT_ID + "\"}"
                : "{\"charge\":{\"status\":\"" + chargeStatus + "\",\"value\":3090,\"correlationID\":\"" + PAYMENT_ID
                        + "\",\"brCode\":\"" + BR_CODE + "\",\"expiresDate\":\"2026-12-12T12:05:00.000Z\"}}";
        if ("DELETE".equals(exchange.getRequestMethod())) {
            chargeStatus = "EXPIRED";
        }
        byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private OpenPixPaymentGateway gateway(long readTimeoutMs) {
        return new OpenPixPaymentGateway(RestClient.builder(), "http://127.0.0.1:" + server.getAddress().getPort(),
                APP_ID, 500, readTimeoutMs);
    }

    @Test
    void theRealClientSendsTheDocumentedRequestsAndReadsTheCharge() {
        OpenPixPaymentGateway gateway = gateway(2_000);

        PaymentGatewayResponse created = gateway.createPayment(new PaymentGatewayRequest(PAYMENT_ID, new BigDecimal("30.90")));
        PaymentGatewayStatus pending = gateway.fetchPayment(PAYMENT_ID);
        PaymentGatewayStatus cancelled = gateway.cancelPayment(PAYMENT_ID);

        assertThat(created.copyPaste()).isEqualTo(BR_CODE);
        assertThat(created.checkoutUrl()).isNull();
        assertThat(pending.state()).isEqualTo(PaymentEventType.PROVIDER_ACCEPTED);
        assertThat(cancelled.state()).isEqualTo(PaymentEventType.PAYMENT_EXPIRED);

        assertThat(seen).extracting(Seen::method).containsExactly("POST", "GET", "GET", "DELETE", "GET");
        assertThat(seen).extracting(Seen::authorization).containsOnly(APP_ID);
        assertThat(seen.get(0).target()).isEqualTo("/api/v1/charge?return_existing=true");
        assertThat(seen.get(0).body())
                .isEqualTo("{\"correlationID\":\"" + PAYMENT_ID + "\",\"value\":3090,\"expiresIn\":300}");
        assertThat(seen.subList(1, 5)).extracting(Seen::target).containsOnly("/api/v1/charge/" + PAYMENT_ID);
    }

    @Test
    void aProviderThatNeverRespondsEndsEveryOperationAsUnavailableWithinTheReadTimeout() {
        silent = true;
        OpenPixPaymentGateway gateway = gateway(300);
        long start = System.nanoTime();

        assertThatThrownBy(() -> gateway.createPayment(new PaymentGatewayRequest(PAYMENT_ID, new BigDecimal("30.90"))))
                .isInstanceOf(PaymentGatewayUnavailableException.class);
        assertThatThrownBy(() -> gateway.fetchPayment(PAYMENT_ID)).isInstanceOf(PaymentGatewayUnavailableException.class);
        assertThatThrownBy(() -> gateway.cancelPayment(PAYMENT_ID)).isInstanceOf(PaymentGatewayUnavailableException.class);

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(6));
        assertThat(seen).extracting(Seen::method).as("o cancelamento parou na consulta").doesNotContain("DELETE");
    }

    @Test
    void aProviderThatIsDownIsAnAmbiguousResult() {
        OpenPixPaymentGateway gateway = gateway(300);
        server.stop(0);

        assertThatThrownBy(() -> gateway.fetchPayment(PAYMENT_ID)).isInstanceOf(PaymentGatewayUnavailableException.class);
    }

    @Test
    void aRedirectFromTheProviderIsNeverFollowedSoTheCredentialGoesNowhereElse() {
        redirecting = true;
        OpenPixPaymentGateway gateway = gateway(2_000);

        assertThatThrownBy(() -> gateway.createPayment(new PaymentGatewayRequest(PAYMENT_ID, new BigDecimal("30.90"))))
                .isInstanceOf(PaymentGatewayInvalidResponseException.class);
        assertThatThrownBy(() -> gateway.fetchPayment(PAYMENT_ID)).isInstanceOf(PaymentGatewayInvalidResponseException.class);

        assertThat(seen).hasSize(2);
        assertThat(seen).extracting(Seen::target).noneMatch(target -> target.startsWith("/outro-destino"));
    }
}
