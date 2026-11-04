package com.pedacinhodemaria.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * S38.1 — teto de corpo do HmacAuthenticationFilter. Teste de unidade: exercita
 * o filtro real com requisições simuladas. NÃO comprova o comportamento do
 * transporte HTTP do Tomcat (chunked real, descarte do corpo após a resposta);
 * isso é coberto separadamente, fora desta classe.
 *
 * O ProbeRequest controla o Content-Length declarado e conta quantos bytes
 * foram realmente lidos do stream, o que permite provar "rejeita sem ler" e
 * "lê no máximo limite + 1".
 */
class HmacAuthenticationFilterBodyLimitTest {

    private static final String SECRET = "test-secret-limite-de-corpo";
    private static final int LIMIT = 1024;

    private HmacAuthenticationFilter filter;

    @BeforeEach
    void setUp() {
        filter = new HmacAuthenticationFilter(new HmacSignatureVerifier(SECRET), LIMIT);
    }

    @Test
    void corpoExatamenteNoLimiteComAssinaturaValidaChegaAoControllerComOsMesmosBytes() throws Exception {
        byte[] body = "x".repeat(LIMIT).getBytes(StandardCharsets.UTF_8);
        long timestamp = Instant.now().getEpochSecond();
        ProbeRequest request = signedRequest(body, LIMIT, timestamp);
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        ArgumentCaptor<ServletRequest> forwarded = ArgumentCaptor.forClass(ServletRequest.class);
        verify(chain, times(1)).doFilter(forwarded.capture(), any());
        assertThat(forwarded.getValue().getInputStream().readAllBytes()).isEqualTo(body);
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    void corpoComAcentosChegaAoControllerSemAlteracaoDeBytes() throws Exception {
        byte[] body = "{\"providerEventId\":\"mp-é-ç-ã\"}".getBytes(StandardCharsets.UTF_8);
        long timestamp = Instant.now().getEpochSecond();
        ProbeRequest request = signedRequest(body, body.length, timestamp);
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, new MockHttpServletResponse(), chain);

        ArgumentCaptor<ServletRequest> forwarded = ArgumentCaptor.forClass(ServletRequest.class);
        verify(chain).doFilter(forwarded.capture(), any());
        assertThat(forwarded.getValue().getInputStream().readAllBytes()).isEqualTo(body);
    }

    @Test
    void umByteAcimaDoLimiteSemContentLengthERejeitadoComPayloadTooLarge() throws Exception {
        byte[] body = "x".repeat(LIMIT + 1).getBytes(StandardCharsets.UTF_8);
        long timestamp = Instant.now().getEpochSecond();
        ProbeRequest request = signedRequest(body, -1, timestamp); // sem Content-Length, como em chunked
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        verify(chain, never()).doFilter(any(), any());
        assertThat(response.getStatus()).isEqualTo(413);
        assertThat(response.getHeader("Connection")).isEqualTo("close");
        assertThat(response.getContentAsString()).contains("\"status\":413").contains("Payload Too Large");
    }

    @Test
    void contentLengthDeclaradoAcimaDoLimiteERejeitadoSemLerNenhumByte() throws Exception {
        long timestamp = Instant.now().getEpochSecond();
        ProbeRequest request = requestOf(new RepeatingStream(5L * 1024 * 1024, false), 5L * 1024 * 1024);
        request.addHeader("X-Timestamp", String.valueOf(timestamp));
        request.addHeader("X-Signature", "assinatura-qualquer");
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        verify(chain, never()).doFilter(any(), any());
        assertThat(response.getStatus()).isEqualTo(413);
        assertThat(request.streamWasOpened()).isFalse();
        assertThat(request.bytesServed()).isZero();
    }

    @Test
    void fluxoInfinitoSemContentLengthLeNoMaximoLimiteMaisUmByte() throws Exception {
        long timestamp = Instant.now().getEpochSecond();
        ProbeRequest request = requestOf(new RepeatingStream(0, true), -1);
        request.addHeader("X-Timestamp", String.valueOf(timestamp));
        request.addHeader("X-Signature", "assinatura-qualquer");
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        verify(chain, never()).doFilter(any(), any());
        assertThat(response.getStatus()).isEqualTo(413);
        assertThat(request.bytesServed()).isLessThanOrEqualTo(LIMIT + 1L);
    }

    @Test
    void requisicaoSemHeadersDeAssinaturaNaoLeOCorpo() throws Exception {
        ProbeRequest request = requestOf(new RepeatingStream(5L * 1024 * 1024, false), -1);
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        verify(chain, never()).doFilter(any(), any());
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(request.streamWasOpened()).isFalse();
    }

    @Test
    void timestampNaoNumericoNaoLeOCorpo() throws Exception {
        ProbeRequest request = requestOf(new RepeatingStream(5L * 1024 * 1024, false), -1);
        request.addHeader("X-Timestamp", "ontem");
        request.addHeader("X-Signature", "assinatura-qualquer");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, mock(FilterChain.class));

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(request.streamWasOpened()).isFalse();
    }

    @Test
    void assinaturaInvalidaComCorpoPequenoContinuaRetornando401() throws Exception {
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        ProbeRequest request = requestOf(new ByteStream(body), body.length);
        request.addHeader("X-Timestamp", String.valueOf(Instant.now().getEpochSecond()));
        request.addHeader("X-Signature", "assinatura-forjada");
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        verify(chain, never()).doFilter(any(), any());
        assertThat(response.getStatus()).isEqualTo(401);
    }

    @Test
    void respostaDe413NaoVazaDetalhesInternos() throws Exception {
        byte[] body = "x".repeat(LIMIT + 1).getBytes(StandardCharsets.UTF_8);
        ProbeRequest request = signedRequest(body, -1, Instant.now().getEpochSecond());
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, mock(FilterChain.class));

        assertThat(response.getContentAsString())
                .doesNotContain("Exception")
                .doesNotContain("com.pedacinhodemaria")
                .doesNotContain(String.valueOf(LIMIT));
    }

    @Test
    void construtorDeUmArgumentoUsaOTetoPadraoDeSessentaEQuatroKiB() throws Exception {
        HmacAuthenticationFilter defaultFilter = new HmacAuthenticationFilter(new HmacSignatureVerifier(SECRET));
        int limit = HmacAuthenticationFilter.DEFAULT_MAX_BODY_BYTES;
        long timestamp = Instant.now().getEpochSecond();

        byte[] atLimit = new byte[limit];
        Arrays.fill(atLimit, (byte) 'a');
        FilterChain acceptedChain = mock(FilterChain.class);
        defaultFilter.doFilter(signedRequest(atLimit, -1, timestamp), new MockHttpServletResponse(), acceptedChain);
        verify(acceptedChain, times(1)).doFilter(any(), any());

        byte[] overLimit = new byte[limit + 1];
        Arrays.fill(overLimit, (byte) 'a');
        MockHttpServletResponse rejected = new MockHttpServletResponse();
        FilterChain rejectedChain = mock(FilterChain.class);
        defaultFilter.doFilter(signedRequest(overLimit, -1, timestamp), rejected, rejectedChain);
        verify(rejectedChain, never()).doFilter(any(), any());
        assertThat(rejected.getStatus()).isEqualTo(413);
    }

    @Test
    void tetoInvalidoEhRejeitadoNaConstrucao() {
        HmacSignatureVerifier verifier = new HmacSignatureVerifier(SECRET);

        assertThatThrownBy(() -> new HmacAuthenticationFilter(verifier, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new HmacAuthenticationFilter(verifier, -1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new HmacAuthenticationFilter(verifier, Integer.MAX_VALUE))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ---- apoio ----------------------------------------------------------------

    private ProbeRequest signedRequest(byte[] body, long declaredLength, long timestamp) throws Exception {
        ProbeRequest request = requestOf(new ByteStream(body), declaredLength);
        request.addHeader("X-Timestamp", String.valueOf(timestamp));
        request.addHeader("X-Signature", sign(body, timestamp));
        return request;
    }

    private ProbeRequest requestOf(InputStream stream, long declaredLength) {
        MockHttpServletRequest delegate = new MockHttpServletRequest("POST", "/internal/payments/abc/events");
        return new ProbeRequest(delegate, stream, declaredLength);
    }

    private String sign(byte[] body, long timestamp) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        mac.update((timestamp + ".").getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(mac.doFinal(body));
    }

    /** Request que controla o Content-Length declarado e conta o que foi lido do corpo. */
    private static final class ProbeRequest extends HttpServletRequestWrapper {

        private final MockHttpServletRequest delegate;
        private final CountingInput input;
        private final long declaredLength;
        private boolean opened;

        ProbeRequest(MockHttpServletRequest delegate, InputStream source, long declaredLength) {
            super(delegate);
            this.delegate = delegate;
            this.input = new CountingInput(source);
            this.declaredLength = declaredLength;
        }

        void addHeader(String name, String value) {
            delegate.addHeader(name, value);
        }

        boolean streamWasOpened() {
            return opened;
        }

        long bytesServed() {
            return input.served;
        }

        @Override
        public ServletInputStream getInputStream() {
            opened = true;
            return input;
        }

        @Override
        public long getContentLengthLong() {
            return declaredLength;
        }

        @Override
        public int getContentLength() {
            return declaredLength > Integer.MAX_VALUE ? -1 : (int) declaredLength;
        }
    }

    private static final class CountingInput extends ServletInputStream {

        private final InputStream source;
        private long served;

        CountingInput(InputStream source) {
            this.source = source;
        }

        @Override
        public int read() throws IOException {
            int value = source.read();
            if (value >= 0) {
                served++;
            }
            return value;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            int count = source.read(buffer, offset, length);
            if (count > 0) {
                served += count;
            }
            return count;
        }

        @Override
        public boolean isFinished() {
            return false;
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setReadListener(ReadListener readListener) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class ByteStream extends ByteArrayInputStream {
        ByteStream(byte[] data) {
            super(data);
        }
    }

    /** Gera bytes sob demanda: finito (total bytes) ou infinito, sem alocar o corpo. */
    private static final class RepeatingStream extends InputStream {

        private final long total;
        private final boolean infinite;
        private long produced;

        RepeatingStream(long total, boolean infinite) {
            this.total = total;
            this.infinite = infinite;
        }

        @Override
        public int read() {
            if (!infinite && produced >= total) {
                return -1;
            }
            produced++;
            return 'a';
        }

        @Override
        public int read(byte[] buffer, int offset, int length) {
            if (!infinite && produced >= total) {
                return -1;
            }
            int count = infinite ? length : (int) Math.min(length, total - produced);
            Arrays.fill(buffer, offset, offset + count, (byte) 'a');
            produced += count;
            return count;
        }
    }
}
