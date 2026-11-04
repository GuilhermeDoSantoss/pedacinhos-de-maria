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
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * S38 P4 — transporte HTTP REAL do RequestBodyLimitFilter (Tomcat embutido em loopback, sockets
 * crus). Prova, no container, o caminho sem Content-Length: o corpo chunked começa a ser lido pelo
 * "controller", o stream conta os bytes e a leitura é interrompida no limite, com 413. As rotas
 * e tetos são os de produção (RequestBodyLimitFilter.defaultRules). Mesmas ressalvas de
 * HmacAuthenticationFilterTransportTest sobre asserções que dependem de corrida de TCP.
 */
class RequestBodyLimitTransportTest {

    private static final String LOGIN = "/api/v1/auth/login";
    private static final int LOGIN_LIMIT = 8 * 1024;
    private static final int TIMEOUT_MS = 5_000;
    private static final int MAX_SWALLOW_BYTES = 2 * 1024 * 1024;

    private static ProbeServlet servlet;
    private static EmbeddedTomcatServer server;

    @BeforeAll
    static void startServer() {
        servlet = new ProbeServlet();
        server = new EmbeddedTomcatServer(
                new RequestBodyLimitFilter(RequestBodyLimitFilter.defaultRules(),
                        RequestBodyLimitFilter.DEFAULT_API_LIMIT_BYTES, new HttpErrorResponseWriter(List.of())),
                "/api/*", servlet, MAX_SWALLOW_BYTES);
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
    void contentLengthAcimaDoLimiteRecebe413AntesDeQualquerByteDoCorpo() throws Exception {
        try (RawHttpClient client = connect()) {
            client.send(RawHttpClient.requestHead("POST", LOGIN, fixedLengthHeaders(100_000)));

            RawHttpClient.Response response = client.readResponse(); // nenhum byte de corpo enviado
            assertThat(response.status()).isEqualTo(413);
            assertThat(response.headers().get("connection")).isEqualToIgnoringCase("close");
            assertThat(response.bodyText()).contains("\"status\":413");
        }
        assertThat(servlet.invocations()).isZero();
    }

    @Test
    void chunkedAcimaDoLimiteComecaALerMasALeituraEInterrompidaNoLimiteCom413() throws Exception {
        RawHttpClient.Response response = postChunked(LOGIN, chunksOf(LOGIN_LIMIT + 1));

        assertThat(response.status()).isEqualTo(413);
        assertThat(servlet.invocations()).as("o controller começou a ler").isEqualTo(1);
        assertThat(servlet.completedReads()).as("mas a leitura nunca terminou").isZero();
    }

    @Test
    void chunkedExatamenteNoLimiteChegaIntacto() throws Exception {
        RawHttpClient.Response response = postChunked(LOGIN, chunksOf(LOGIN_LIMIT));

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.bodyText()).isEqualTo(ProbeServlet.expectedBody(filled(LOGIN_LIMIT)));
    }

    @Test
    void contentLengthNoLimiteChegaIntactoEUmByteAMaisRecebe413() throws Exception {
        RawHttpClient.Response accepted = postFixed(LOGIN, filled(LOGIN_LIMIT));
        servlet.reset();
        RawHttpClient.Response rejected = postFixed(LOGIN, filled(LOGIN_LIMIT + 1));

        assertThat(accepted.status()).isEqualTo(200);
        assertThat(accepted.bodyText()).isEqualTo(ProbeServlet.expectedBody(filled(LOGIN_LIMIT)));
        assertThat(rejected.status()).isEqualTo(413);
        assertThat(servlet.invocations()).isZero();
    }

    @Test
    void rotaNovaSemRegraUsaOTetoPadraoDe64KiB() throws Exception {
        String path = "/api/v1/rota-nova";

        assertThat(postFixed(path, filled(64 * 1024)).status()).isEqualTo(200);
        assertThat(postFixed(path, filled(64 * 1024 + 1)).status()).isEqualTo(413);
    }

    @Test
    void preflightOptionsNaoEFiltrado() throws Exception {
        try (RawHttpClient client = connect()) {
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("Origin", "https://app.pedacinho.example");
            headers.put("Access-Control-Request-Method", "POST");
            client.send(RawHttpClient.requestHead("OPTIONS", LOGIN, headers));

            assertThat(client.readResponse().status()).isEqualTo(200);
        }
        assertThat(servlet.invocations()).isEqualTo(1);
    }

    @Test
    void depoisDeUmaRejeicaoUmaNovaConexaoContinuaSendoAtendida() throws Exception {
        try (RawHttpClient client = connect()) {
            client.send(RawHttpClient.requestHead("POST", LOGIN, fixedLengthHeaders(5 * 1024 * 1024)));
            assertThat(client.readResponse().status()).isEqualTo(413);
        }

        assertThat(postFixed(LOGIN, filled(100)).status()).isEqualTo(200);
    }

    // ---- apoio ----------------------------------------------------------------

    private static RawHttpClient connect() throws IOException {
        return new RawHttpClient(server.port(), TIMEOUT_MS);
    }

    private static byte[] filled(int size) {
        byte[] data = new byte[size];
        Arrays.fill(data, (byte) 'x');
        return data;
    }

    private static Map<String, String> fixedLengthHeaders(long contentLength) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/json");
        headers.put("Content-Length", String.valueOf(contentLength));
        return headers;
    }

    /** Divide totalBytes em chunks de até 1024 bytes. */
    private static byte[][] chunksOf(int totalBytes) {
        int full = totalBytes / 1024;
        int rest = totalBytes % 1024;
        byte[][] chunks = new byte[full + (rest > 0 ? 1 : 0)][];
        for (int i = 0; i < full; i++) {
            chunks[i] = filled(1024);
        }
        if (rest > 0) {
            chunks[full] = filled(rest);
        }
        return chunks;
    }

    private static RawHttpClient.Response postFixed(String path, byte[] body) throws Exception {
        try (RawHttpClient client = connect()) {
            client.send(RawHttpClient.requestHead("POST", path, fixedLengthHeaders(body.length)));
            sendIgnoringResets(client, body);
            return client.readResponse();
        }
    }

    private static RawHttpClient.Response postChunked(String path, byte[][] chunks) throws Exception {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/json");
        headers.put("Transfer-Encoding", "chunked");
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        for (byte[] chunk : chunks) {
            payload.write(RawHttpClient.chunk(chunk));
        }
        payload.write(RawHttpClient.LAST_CHUNK);

        try (RawHttpClient client = connect()) {
            client.send(RawHttpClient.requestHead("POST", path, headers));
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
