package com.pedacinhodemaria.config;

import com.pedacinhodemaria.testsupport.http.EmbeddedTomcatServer;
import com.pedacinhodemaria.testsupport.http.ProbeServlet;
import com.pedacinhodemaria.testsupport.http.RawHttpClient;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * S38 P1.2 — transporte HTTP REAL do HmacAuthenticationFilter: Tomcat embutido em loopback (porta
 * aleatória, sem Spring, sem MongoDB, sem rede externa) e sockets crus para controlar
 * Content-Length, chunked, corpo parcial e reaproveitamento de conexão. Diferente dos testes
 * MockMvc, aqui é o Tomcat quem lê, responde e fecha a conexão.
 *
 * Só há asserções sobre o que é determinístico: o instante em que a resposta chega em relação ao
 * envio do corpo, os bytes entregues ao servlet, o fechamento da conexão depois que o corpo é
 * entregue e a ausência de dessincronização. Cenários que dependem de corrida de TCP (por exemplo
 * reset da conexão quando o cliente continua enviando) ficam deliberadamente sem asserção.
 */
class HmacAuthenticationFilterTransportTest {

    private static final String SECRET = "test-secret-transporte";
    private static final String PATH = "/internal/payments/pay-1/events";
    private static final int LIMIT = 2048;
    private static final int TIMEOUT_MS = 5_000;
    /** Mesmo valor declarado em application.yml (server.tomcat.max-swallow-size). */
    private static final int MAX_SWALLOW_BYTES = 2 * 1024 * 1024;

    private static ProbeServlet servlet;
    private static EmbeddedTomcatServer server;

    @BeforeAll
    static void startServer() {
        servlet = new ProbeServlet();
        server = new EmbeddedTomcatServer(
                new HmacAuthenticationFilter(new HmacSignatureVerifier(SECRET), LIMIT),
                "/internal/payments/*", servlet, MAX_SWALLOW_BYTES);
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
    void contentLengthAcimaDoLimiteRecebe413AntesDeQualquerByteDoCorpoEAConexaoFechaDepoisQueOCorpoEEntregue()
            throws Exception {
        int declared = 100_000;

        try (RawHttpClient client = connect()) {
            client.send(RawHttpClient.requestHead("POST", PATH, headers(declared, "assinatura-qualquer", now())));

            // Nenhum byte de corpo foi enviado ainda: se o filtro tentasse ler, esta leitura estouraria o timeout.
            RawHttpClient.Response response = client.readResponse();
            assertThat(response.status()).isEqualTo(413);
            assertThat(response.headers().get("connection")).isEqualToIgnoringCase("close");

            deliverBodyIgnoringResets(client, new byte[declared]);
            assertThat(client.waitForPeerClose()).as("servidor fechou a conexão").isTrue();
        }
        assertThat(servlet.invocations()).isZero();
    }

    @Test
    void semHeadersDeAssinaturaComCorpoGrandeDeclaradoRecebe401AntesDeQualquerByteDoCorpo() throws Exception {
        int declared = 100_000;

        try (RawHttpClient client = connect()) {
            client.send(RawHttpClient.requestHead("POST", PATH, noSignatureHeaders(declared)));

            RawHttpClient.Response response = client.readResponse();
            assertThat(response.status()).isEqualTo(401);
            deliverBodyIgnoringResets(client, new byte[declared]);
        }
        assertThat(servlet.invocations()).isZero();
    }

    @Test
    void corpoExatamenteNoLimiteComContentLengthChegaAoServletComOsMesmosBytes() throws Exception {
        byte[] body = filled(LIMIT);

        RawHttpClient.Response response = postFixed(body, now());

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.bodyText()).isEqualTo(ProbeServlet.expectedBody(body));
        assertThat(servlet.invocations()).isEqualTo(1);
    }

    @Test
    void umByteAcimaDoLimiteComContentLengthRecebe413ENaoAlcancaOServlet() throws Exception {
        byte[] body = filled(LIMIT + 1);

        RawHttpClient.Response response = postFixed(body, now());

        assertThat(response.status()).isEqualTo(413);
        assertThat(servlet.invocations()).isZero();
    }

    @Test
    void postSemContentLengthNemChunkedEUmCorpoVazioEChegaComAssinaturaValida() throws Exception {
        long timestamp = now();
        byte[] empty = new byte[0];

        try (RawHttpClient client = connect()) {
            Map<String, String> headers = baseHeaders(timestamp, sign(empty, timestamp));
            client.send(RawHttpClient.requestHead("POST", PATH, headers));

            RawHttpClient.Response response = client.readResponse();
            assertThat(response.status()).isEqualTo(200);
            assertThat(response.bodyText()).isEqualTo(ProbeServlet.expectedBody(empty));
        }
    }

    @Test
    void chunkedNoLimiteChegaAoServletComOsMesmosBytes() throws Exception {
        byte[] body = filled(LIMIT);
        long timestamp = now();

        RawHttpClient.Response response = postChunked(timestamp, sign(body, timestamp),
                Arrays.copyOfRange(body, 0, 1024), Arrays.copyOfRange(body, 1024, LIMIT));

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.bodyText()).isEqualTo(ProbeServlet.expectedBody(body));
        assertThat(servlet.invocations()).isEqualTo(1);
    }

    @Test
    void chunkedUmByteAcimaDoLimiteRecebe413ENaoAlcancaOServlet() throws Exception {
        byte[] body = filled(LIMIT + 1);
        long timestamp = now();

        RawHttpClient.Response response = postChunked(timestamp, sign(body, timestamp),
                Arrays.copyOfRange(body, 0, 1024), Arrays.copyOfRange(body, 1024, 2048), new byte[]{'x'});

        assertThat(response.status()).isEqualTo(413);
        assertThat(servlet.invocations()).isZero();
    }

    @Test
    void corpoInterrompidoAntesDoTerminoNaoAlcancaOServletEOServidorContinuaServindo() throws Exception {
        long timestamp = now();
        try (RawHttpClient client = connect()) {
            client.send(RawHttpClient.requestHead("POST", PATH, headers(1000, "assinatura-qualquer", timestamp)));
            client.send(new byte[10]); // promete 1000 bytes, envia 10 e desiste
        }

        byte[] body = filled(100);
        RawHttpClient.Response next = postFixed(body, now());

        assertThat(next.status()).isEqualTo(200);
        assertThat(next.bodyText()).isEqualTo(ProbeServlet.expectedBody(body));
        assertThat(servlet.invocations()).as("só a requisição completa chegou ao servlet").isEqualTo(1);
    }

    @Test
    void depoisDeUmaRejeicao401AConexaoNuncaDessincronizaORestoDoCorpoNaoViraNovaRequisicao() throws Exception {
        byte[] leftover = filled(50);
        byte[] body = filled(100);
        long timestamp = now();
        String validRequest = RawHttpClient.requestHead("POST", PATH, headers(body.length, sign(body, timestamp), timestamp));

        RawHttpClient.Response second = null;
        try (RawHttpClient client = connect()) {
            client.send(RawHttpClient.requestHead("POST", PATH, noSignatureHeaders(leftover.length)));
            client.send(leftover);
            assertThat(client.readResponse().status()).isEqualTo(401);

            try {
                client.send(validRequest);
                client.send(body);
                second = client.readResponse();
            } catch (IOException closedByServer) {
                // O Tomcat pode fechar a conexão depois do 401; é aceitável. O proibido é responder errado.
            }
        }
        if (second == null) {
            try (RawHttpClient fresh = connect()) {
                fresh.send(validRequest);
                fresh.send(body);
                second = fresh.readResponse();
            }
        }

        assertThat(second.status()).isEqualTo(200);
        assertThat(second.bodyText()).isEqualTo(ProbeServlet.expectedBody(body));
        assertThat(servlet.invocations()).isEqualTo(1);
    }

    @Test
    void contentLengthAcimaDoMaxSwallowSizeRecebe413ENaoDerrubaOServidor() throws Exception {
        try (RawHttpClient client = connect()) {
            client.send(RawHttpClient.requestHead("POST", PATH, headers(5 * 1024 * 1024, "assinatura-qualquer", now())));

            RawHttpClient.Response response = client.readResponse();
            assertThat(response.status()).isEqualTo(413);
        }

        byte[] body = filled(100);
        RawHttpClient.Response next = postFixed(body, now());
        assertThat(next.status()).isEqualTo(200);
        assertThat(servlet.invocations()).isEqualTo(1);
    }

    // ---- apoio ----------------------------------------------------------------

    private static RawHttpClient connect() throws IOException {
        return new RawHttpClient(server.port(), TIMEOUT_MS);
    }

    private static long now() {
        return Instant.now().getEpochSecond();
    }

    private static byte[] filled(int size) {
        byte[] data = new byte[size];
        Arrays.fill(data, (byte) 'x');
        return data;
    }

    private static Map<String, String> baseHeaders(long timestamp, String signature) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/json");
        headers.put("X-Timestamp", String.valueOf(timestamp));
        headers.put("X-Signature", signature);
        return headers;
    }

    private static Map<String, String> headers(long contentLength, String signature, long timestamp) {
        Map<String, String> headers = baseHeaders(timestamp, signature);
        headers.put("Content-Length", String.valueOf(contentLength));
        return headers;
    }

    private static Map<String, String> noSignatureHeaders(long contentLength) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/json");
        headers.put("Content-Length", String.valueOf(contentLength));
        return headers;
    }

    private static RawHttpClient.Response postFixed(byte[] body, long timestamp) throws Exception {
        try (RawHttpClient client = connect()) {
            client.send(RawHttpClient.requestHead("POST", PATH, headers(body.length, sign(body, timestamp), timestamp)));
            deliverBodyIgnoringResets(client, body);
            return client.readResponse();
        }
    }

    private static RawHttpClient.Response postChunked(long timestamp, String signature, byte[]... chunks) throws Exception {
        Map<String, String> headers = baseHeaders(timestamp, signature);
        headers.put("Transfer-Encoding", "chunked");
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        for (byte[] chunk : chunks) {
            payload.write(RawHttpClient.chunk(chunk));
        }
        payload.write(RawHttpClient.LAST_CHUNK);

        try (RawHttpClient client = connect()) {
            client.send(RawHttpClient.requestHead("POST", PATH, headers));
            deliverBodyIgnoringResets(client, payload.toByteArray());
            return client.readResponse();
        }
    }

    /** O servidor pode responder e fechar antes de o corpo terminar de ser enviado: um reset aqui não é falha do teste. */
    private static void deliverBodyIgnoringResets(RawHttpClient client, byte[] body) {
        try {
            client.send(body);
        } catch (IOException serverAlreadyClosed) {
            // resposta já enviada; o que importa é o que o cliente consegue ler dela
        }
    }

    private static String sign(byte[] body, long timestamp) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        mac.update((timestamp + ".").getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(mac.doFinal(body));
    }
}
