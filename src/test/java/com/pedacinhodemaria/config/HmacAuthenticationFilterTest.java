package com.pedacinhodemaria.config;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class HmacAuthenticationFilterTest {

    private static final String SECRET = "test-secret-do-filtro-hmac";
    private static final String BODY = "{\"providerEventId\":\"evt-1\",\"eventType\":\"PAYMENT_APPROVED\"}";

    private HmacAuthenticationFilter filter;

    @BeforeEach
    void setUp() {
        filter = new HmacAuthenticationFilter(new HmacSignatureVerifier(SECRET));
    }

    @Test
    void permiteRequisicaoComAssinaturaValida() throws Exception {
        long timestamp = Instant.now().getEpochSecond();
        MockHttpServletRequest request = requestWithBody(BODY);
        request.addHeader("X-Timestamp", String.valueOf(timestamp));
        request.addHeader("X-Signature", sign(BODY, timestamp));
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        verify(chain, times(1)).doFilter(any(), any());
        assertThat(response.getStatus()).isEqualTo(200); // MockHttpServletResponse não alterado pelo filtro
    }

    @Test
    void rejeitaQuandoHeaderDeAssinaturaEstaAusente() throws Exception {
        long timestamp = Instant.now().getEpochSecond();
        MockHttpServletRequest request = requestWithBody(BODY);
        request.addHeader("X-Timestamp", String.valueOf(timestamp));
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        verify(chain, never()).doFilter(any(), any());
        assertThat(response.getStatus()).isEqualTo(401);
    }

    @Test
    void rejeitaQuandoHeaderDeTimestampEstaAusente() throws Exception {
        MockHttpServletRequest request = requestWithBody(BODY);
        request.addHeader("X-Signature", "qualquer-coisa");
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        verify(chain, never()).doFilter(any(), any());
        assertThat(response.getStatus()).isEqualTo(401);
    }

    @Test
    void rejeitaQuandoTimestampNaoENumerico() throws Exception {
        MockHttpServletRequest request = requestWithBody(BODY);
        request.addHeader("X-Timestamp", "nao-e-um-numero");
        request.addHeader("X-Signature", "qualquer-coisa");
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        verify(chain, never()).doFilter(any(), any());
        assertThat(response.getStatus()).isEqualTo(401);
    }

    @Test
    void rejeitaQuandoAssinaturaNaoConfereComOCorpo() throws Exception {
        long timestamp = Instant.now().getEpochSecond();
        MockHttpServletRequest request = requestWithBody(BODY);
        request.addHeader("X-Timestamp", String.valueOf(timestamp));
        request.addHeader("X-Signature", sign("{\"corpo\":\"diferente\"}", timestamp));
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        verify(chain, never()).doFilter(any(), any());
        assertThat(response.getStatus()).isEqualTo(401);
    }

    @Test
    void rejeitaQuandoTimestampEstaForaDaToleranciaMesmoComAssinaturaCorretamenteCalculada() throws Exception {
        long timestampAntigo = Instant.now().minusSeconds(600).getEpochSecond();
        MockHttpServletRequest request = requestWithBody(BODY);
        request.addHeader("X-Timestamp", String.valueOf(timestampAntigo));
        request.addHeader("X-Signature", sign(BODY, timestampAntigo));
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        verify(chain, never()).doFilter(any(), any());
        assertThat(response.getStatus()).isEqualTo(401);
    }

    private MockHttpServletRequest requestWithBody(String body) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/internal/payments/abc/events");
        request.setContent(body.getBytes(StandardCharsets.UTF_8));
        return request;
    }

    private String sign(String body, long timestamp) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        mac.update((timestamp + ".").getBytes(StandardCharsets.UTF_8));
        byte[] result = mac.doFinal(body.getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(result);
    }
}