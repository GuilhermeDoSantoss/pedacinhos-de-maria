package com.pedacinhodemaria.config;

import com.pedacinhodemaria.shared.exception.RequestBodyTooLargeException;
import com.pedacinhodemaria.testsupport.http.ProbeRequest;
import com.pedacinhodemaria.testsupport.http.RepeatingStream;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * S38 P4 — RequestBodyLimitFilter. Teste de unidade com requests simuladas: prova a lógica de
 * contagem e a ordem das decisões, não o transporte real do Tomcat (ver RequestBodyLimitTransportTest).
 */
class RequestBodyLimitFilterTest {

    private static final String LOGIN = "/api/v1/auth/login";

    private final RequestBodyLimitFilter filter = new RequestBodyLimitFilter(
            RequestBodyLimitFilter.defaultRules(), RequestBodyLimitFilter.DEFAULT_API_LIMIT_BYTES,
            new HttpErrorResponseWriter(List.of("https://app.pedacinho.example")));

    private record Result(MockHttpServletResponse response, boolean reachedController, int bytesSeenByController) {
    }

    private Result run(ProbeRequest request) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean reached = new AtomicBoolean();
        AtomicReference<byte[]> seen = new AtomicReference<>(new byte[0]);
        filter.doFilter(request, response, (req, res) -> {
            reached.set(true);
            seen.set(((HttpServletRequest) req).getInputStream().readAllBytes());
        });
        return new Result(response, reached.get(), seen.get().length);
    }

    private ProbeRequest request(String method, String path, long declared, long actualBytes) {
        return new ProbeRequest(method, path, RepeatingStream.ofSize(actualBytes), declared);
    }

    @Test
    void contentLengthDeclaradoAcimaDoLimiteRetorna413SemLerNenhumByte() throws Exception {
        ProbeRequest request = request("POST", LOGIN, 1_048_576, 1_048_576);

        Result result = run(request);

        assertThat(result.response().getStatus()).isEqualTo(413);
        assertThat(result.reachedController()).isFalse();
        assertThat(request.streamWasOpened()).isFalse();
        assertThat(request.bytesServed()).isZero();
        assertThat(result.response().getHeader("Connection")).isEqualTo("close");
        assertThat(result.response().getContentAsString())
                .contains("\"status\":413")
                .contains("Payload Too Large")
                .doesNotContain("Exception")
                .doesNotContain("8192");
    }

    @Test
    void semContentLengthOFluxoInfinitoELidoNoMaximoLimiteMaisUmByteEViraResposta413() throws Exception {
        ProbeRequest request = new ProbeRequest("POST", LOGIN, RepeatingStream.infinite(), -1);

        Result result = run(request);

        assertThat(result.response().getStatus()).isEqualTo(413);
        assertThat(result.reachedController()).isTrue(); // o controller começou a ler e a leitura falhou
        assertThat(request.bytesServed()).isLessThanOrEqualTo(8 * 1024 + 1L);
    }

    @Test
    void aLeituraAcimaDoLimiteLancaRequestBodyTooLargeExceptionEOFiltroAConverteEm413() throws Exception {
        ProbeRequest request = new ProbeRequest("POST", LOGIN, RepeatingStream.ofSize(9000), -1);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        RequestBodyLimitFilter small = new RequestBodyLimitFilter(List.of(), 100, new HttpErrorResponseWriter(List.of()));

        small.doFilter(request, response, (req, res) -> {
            try {
                ((HttpServletRequest) req).getInputStream().readAllBytes();
            } catch (IOException ex) {
                thrown.set(ex);
                throw ex;
            }
        });

        assertThat(thrown.get()).isInstanceOf(RequestBodyTooLargeException.class);
        assertThat(response.getStatus()).isEqualTo(413);
    }

    @Test
    void corpoExatamenteNoLimiteSemContentLengthChegaIntacto() throws Exception {
        byte[] body = new byte[8 * 1024];
        Arrays.fill(body, (byte) 'x');
        ProbeRequest request = new ProbeRequest("POST", LOGIN, new ByteArrayInputStream(body), -1);

        Result result = run(request);

        assertThat(result.response().getStatus()).isEqualTo(200);
        assertThat(result.reachedController()).isTrue();
        assertThat(result.bytesSeenByController()).isEqualTo(8 * 1024);
    }

    @Test
    void umByteAcimaDoLimiteSemContentLengthRetorna413() throws Exception {
        Result result = run(request("POST", LOGIN, -1, 8 * 1024 + 1));

        assertThat(result.response().getStatus()).isEqualTo(413);
    }

    @ParameterizedTest
    @CsvSource({
            "/api/v1/auth/login,8192",
            "/api/v1/auth/register,8192",
            "/api/v1/orders,16384",
            "/api/v1/kitchen/orders/PM-1/status,4096",
            "/api/v1/qualquer-rota-nova,65536"
    })
    void corpoDoTamanhoDoLimiteDaRotaPassaEUmByteAMaisRetorna413(String path, int limit) throws Exception {
        assertThat(run(request("POST", path, limit, limit)).response().getStatus()).isEqualTo(200);
        assertThat(run(request("POST", path, limit + 1L, limit + 1L)).response().getStatus()).isEqualTo(413);
    }

    @ParameterizedTest
    @CsvSource({
            "POST,/internal/payments/pay-1/events",
            "POST,/ws-sockjs/000/abc/xhr_send",
            "GET,/actuator/health",
            "OPTIONS,/api/v1/orders",
            "OPTIONS,/api/v1/auth/login"
    })
    void rotasForaDoEscopoEPreflightNaoSaoFiltradas(String method, String path) throws Exception {
        ProbeRequest request = request(method, path, 5_242_880, 0);

        Result result = run(request);

        assertThat(result.response().getStatus()).isEqualTo(200);
        assertThat(result.reachedController()).isTrue();
    }

    @Test
    void postSemCorpoPassa() throws Exception {
        assertThat(run(request("POST", "/api/v1/orders/PM-1/payment", -1, 0)).reachedController()).isTrue();
        assertThat(run(request("POST", "/api/v1/orders/PM-1/payment", 0, 0)).reachedController()).isTrue();
    }

    @Test
    void leituraPorReaderTambemELimitada() throws Exception {
        ProbeRequest request = new ProbeRequest("POST", LOGIN, RepeatingStream.infinite(), -1);
        MockHttpServletResponse response = new MockHttpServletResponse();
        RequestBodyLimitFilter small = new RequestBodyLimitFilter(List.of(), 100, new HttpErrorResponseWriter(List.of()));

        small.doFilter(request, response, (req, res) -> {
            char[] buffer = new char[512];
            while (((HttpServletRequest) req).getReader().read(buffer) >= 0) {
                // consome até o limite estourar
            }
        });

        assertThat(response.getStatus()).isEqualTo(413);
    }

    @Test
    void naoMisturaGetInputStreamEGetReaderNaMesmaRequisicao() {
        ProbeRequest request = new ProbeRequest("POST", LOGIN, RepeatingStream.ofSize(10), 10);
        RequestBodyLimitFilter small = new RequestBodyLimitFilter(List.of(), 100, new HttpErrorResponseWriter(List.of()));

        assertThatThrownBy(() -> small.doFilter(request, new MockHttpServletResponse(), (req, res) -> {
            ((HttpServletRequest) req).getInputStream();
            ((HttpServletRequest) req).getReader();
        })).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void configuracaoInvalidaFalhaNaConstrucao() {
        HttpErrorResponseWriter writer = new HttpErrorResponseWriter(List.of());

        assertThatThrownBy(() -> new RequestBodyLimitFilter(List.of(), 0, writer))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RequestBodyLimitFilter(
                List.of(new RequestBodyLimitFilter.Rule(java.util.regex.Pattern.compile("x"), 0)), 10, writer))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
