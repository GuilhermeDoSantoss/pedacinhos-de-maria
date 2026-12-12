package com.pedacinhodemaria.config;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * S38.1 (P1.1) — a configuração do teto não pode anular a proteção, e a
 * resposta 413 precisa ser legível. Teste de unidade, sem transporte HTTP real.
 */
class HmacAuthenticationFilterHardeningTest {

    private static final HmacSignatureVerifier VERIFIER = new HmacSignatureVerifier("test-secret-hardening");

    @Test
    void tetoAcimaDoMaximoPermitidoEhRecusadoNaConstrucao() {
        int ceiling = HmacAuthenticationFilter.MAX_ALLOWED_BODY_BYTES;

        assertThatThrownBy(() -> new HmacAuthenticationFilter(VERIFIER, ceiling + 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(String.valueOf(ceiling));
        assertThatThrownBy(() -> new HmacAuthenticationFilter(VERIFIER, 200 * 1024 * 1024))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new HmacAuthenticationFilter(VERIFIER, Integer.MAX_VALUE - 1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void tetoExatamenteNoMaximoPermitidoEhAceito() {
        new HmacAuthenticationFilter(VERIFIER, HmacAuthenticationFilter.MAX_ALLOWED_BODY_BYTES);
        new HmacAuthenticationFilter(VERIFIER, 1);
    }

    @Test
    void oPadraoFicaAbaixoDoMaximoPermitido() {
        assertThat(HmacAuthenticationFilter.DEFAULT_MAX_BODY_BYTES)
                .isPositive()
                .isLessThan(HmacAuthenticationFilter.MAX_ALLOWED_BODY_BYTES);
    }

    @Test
    void respostaDe413EmUtf8SemCorromperAcentos() throws Exception {
        HmacAuthenticationFilter filter = new HmacAuthenticationFilter(VERIFIER, 16);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/internal/payments/abc/events");
        request.setContent("x".repeat(64).getBytes(StandardCharsets.UTF_8));
        request.addHeader("X-Timestamp", "1");
        request.addHeader("X-Signature", "qualquer");
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        verify(chain, never()).doFilter(any(), any());
        assertThat(response.getStatus()).isEqualTo(413);
        assertThat(response.getCharacterEncoding()).isEqualToIgnoringCase("UTF-8");
        assertThat(response.getContentAsString(StandardCharsets.UTF_8)).contains("requisição");
    }
}
