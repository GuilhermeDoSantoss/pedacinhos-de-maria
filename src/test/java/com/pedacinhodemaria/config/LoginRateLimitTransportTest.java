package com.pedacinhodemaria.config;

import com.pedacinhodemaria.testsupport.http.EmbeddedTomcatServer;
import com.pedacinhodemaria.testsupport.http.ProbeServlet;
import com.pedacinhodemaria.testsupport.http.RawHttpClient;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * S38 P4.1 — transporte HTTP REAL do LoginRateLimitFilter (Tomcat embutido em loopback). O filtro
 * lê o corpo (no máximo 8 KiB) para extrair o e-mail e o repassa ao "controller": aqui se prova, no
 * container, que os bytes chegam intactos com Content-Length e com chunked, que corpo acima do
 * limite recebe 413 e que o limite por e-mail devolve 429 com Retry-After pela rede.
 */
class LoginRateLimitTransportTest {

    private static final String LOGIN = "/api/v1/auth/login";
    private static final int TIMEOUT_MS = 5_000;
    private static final int LIMIT = RequestBodyLimitFilter.AUTH_BODY_LIMIT_BYTES;

    private static ProbeServlet servlet;
    private static EmbeddedTomcatServer server;

    @BeforeAll
    static void startServer() {
        servlet = new ProbeServlet();
        LoginRateLimitFilter filter = new LoginRateLimitFilter(
                new FixedWindowRateLimiter(3, Duration.ofMinutes(1), 100, Clock.systemUTC()),
                new RecentSuccessRegistry(Clock.systemUTC(), Duration.ofHours(1), 10),
                new HttpErrorResponseWriter(List.of()));
        server = new EmbeddedTomcatServer(filter, LOGIN, servlet, 2 * 1024 * 1024);
    }

    @AfterAll
    static void stopServer() {
        server.close();
    }

    @BeforeEach
    void resetServlet() {
        servlet.reset();
    }

    @Test
    void corpoComContentLengthChegaAoControladorComOsMesmosBytes() throws Exception {
        byte[] body = json("fixo@x.com", "senha-é-ç");

        RawHttpClient.Response response = postFixed(body);

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.bodyText()).isEqualTo(ProbeServlet.expectedBody(body));
    }

    @Test
    void corpoChunkedChegaAoControladorComOsMesmosBytes() throws Exception {
        byte[] body = json("chunked@x.com", "senha");
        int middle = body.length / 2;

        RawHttpClient.Response response = postChunked(Arrays.copyOfRange(body, 0, middle),
                Arrays.copyOfRange(body, middle, body.length));

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.bodyText()).isEqualTo(ProbeServlet.expectedBody(body));
    }

    @Test
    void contentLengthAcimaDoLimiteRecebe413AntesDeQualquerByteDoCorpo() throws Exception {
        try (RawHttpClient client = connect()) {
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("Content-Type", "application/json");
            headers.put("Content-Length", "100000");
            client.send(RawHttpClient.requestHead("POST", LOGIN, headers));

            RawHttpClient.Response response = client.readResponse(); // nenhum byte de corpo enviado
            assertThat(response.status()).isEqualTo(413);
            assertThat(response.headers().get("connection")).isEqualToIgnoringCase("close");
        }
        assertThat(servlet.invocations()).isZero();
    }

    @Test
    void chunkedAcimaDoLimiteRecebe413ENaoAlcancaOControlador() throws Exception {
        byte[] oversized = new byte[LIMIT + 1];
        Arrays.fill(oversized, (byte) 'x');

        RawHttpClient.Response response = postChunked(Arrays.copyOfRange(oversized, 0, 4096),
                Arrays.copyOfRange(oversized, 4096, oversized.length));

        assertThat(response.status()).isEqualTo(413);
        assertThat(servlet.invocations()).isZero();
    }

    @Test
    void limitePorEmailDevolve429ComRetryAfterPelaRedeESoParaAquelaConta() throws Exception {
        byte[] body = json("alvo@x.com", "senha");
        for (int i = 0; i < 3; i++) {
            assertThat(postFixed(body).status()).isEqualTo(200);
        }

        RawHttpClient.Response rejected = postFixed(body);

        assertThat(rejected.status()).isEqualTo(429);
        assertThat(Long.parseLong(rejected.headers().get("retry-after"))).isBetween(1L, 60L);
        assertThat(rejected.bodyText()).contains("\"status\":429");
        assertThat(servlet.invocations()).isEqualTo(3);
        assertThat(postFixed(json("outra@x.com", "senha")).status()).isEqualTo(200);
    }

    // ---- apoio ----------------------------------------------------------------

    private static byte[] json(String email, String password) {
        return ("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}").getBytes(StandardCharsets.UTF_8);
    }

    private static RawHttpClient connect() throws IOException {
        return new RawHttpClient(server.port(), TIMEOUT_MS);
    }

    private static RawHttpClient.Response postFixed(byte[] body) throws Exception {
        try (RawHttpClient client = connect()) {
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("Content-Type", "application/json");
            headers.put("Content-Length", String.valueOf(body.length));
            client.send(RawHttpClient.requestHead("POST", LOGIN, headers));
            sendIgnoringResets(client, body);
            return client.readResponse();
        }
    }

    private static RawHttpClient.Response postChunked(byte[]... chunks) throws Exception {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/json");
        headers.put("Transfer-Encoding", "chunked");
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        for (byte[] chunk : chunks) {
            payload.write(RawHttpClient.chunk(chunk));
        }
        payload.write(RawHttpClient.LAST_CHUNK);

        try (RawHttpClient client = connect()) {
            client.send(RawHttpClient.requestHead("POST", LOGIN, headers));
            sendIgnoringResets(client, payload.toByteArray());
            return client.readResponse();
        }
    }

    private static void sendIgnoringResets(RawHttpClient client, byte[] data) {
        try {
            client.send(data);
        } catch (IOException serverAlreadyClosed) {
            // resposta já enviada; o que importa é o que o cliente consegue ler dela
        }
    }
}
