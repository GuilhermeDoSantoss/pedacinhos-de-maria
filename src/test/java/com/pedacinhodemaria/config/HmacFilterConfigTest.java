package com.pedacinhodemaria.config;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.core.Ordered;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * S38.1 (P1.1) — verifica a fiação do filtro HMAC: rota, ordem, propriedade
 * opcional com padrão e falha segura com valores inválidos. Sem contexto Spring:
 * o bean é chamado diretamente e a expressão do @Value é resolvida por um
 * StandardEnvironment, o que testa o texto REAL da anotação.
 */
class HmacFilterConfigTest {

    private static final String PROPERTY = "app.internal.payment-events-max-body-bytes";

    private final HmacFilterConfig config = new HmacFilterConfig(new HmacSignatureVerifier("test-secret-config"));

    @Test
    void filtroFicaRegistradoSomenteNaRotaInternaDePagamentos() {
        FilterRegistrationBean<HmacAuthenticationFilter> registration =
                config.hmacAuthenticationFilterRegistration(HmacAuthenticationFilter.DEFAULT_MAX_BODY_BYTES);

        assertThat(registration.getUrlPatterns()).containsExactly("/internal/payments/*");
        assertThat(registration.getFilter()).isInstanceOf(HmacAuthenticationFilter.class);
    }

    @Test
    void ordemDosFiltrosMantemWarmupAntesDoHmac() {
        int hmacOrder = config.hmacAuthenticationFilterRegistration(
                HmacAuthenticationFilter.DEFAULT_MAX_BODY_BYTES).getOrder();
        int warmupOrder = new WarmupFilterConfig(new TrafficReadinessGate())
                .warmupGateFilterRegistration().getOrder();

        assertThat(warmupOrder).isEqualTo(Ordered.HIGHEST_PRECEDENCE);
        assertThat(hmacOrder).isEqualTo(Ordered.HIGHEST_PRECEDENCE + 1);
        assertThat(warmupOrder).isLessThan(hmacOrder);
    }

    @Test
    void semAPropriedadeVale65536() throws Exception {
        assertThat(resolveValueExpression(Map.of())).isEqualTo("65536");
        assertThat(HmacAuthenticationFilter.DEFAULT_MAX_BODY_BYTES).isEqualTo(65536);
    }

    @Test
    void propriedadeValidaEhResolvidaEAplicadaAoFiltro() throws Exception {
        int configured = Integer.parseInt(resolveValueExpression(Map.of(PROPERTY, "32")));
        assertThat(configured).isEqualTo(32);

        HmacAuthenticationFilter filter = config.hmacAuthenticationFilterRegistration(configured).getFilter();
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/internal/payments/abc/events");
        request.setContent("x".repeat(33).getBytes(StandardCharsets.UTF_8));
        request.addHeader("X-Timestamp", "1");
        request.addHeader("X-Signature", "qualquer");
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(413);
        verify(chain, never()).doFilter(any(), any());
    }

    @Test
    void valoresInvalidosFalhamNaInicializacaoEmVezDeDesativarAProtecao() {
        assertThatThrownBy(() -> config.hmacAuthenticationFilterRegistration(0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> config.hmacAuthenticationFilterRegistration(-1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> config.hmacAuthenticationFilterRegistration(
                HmacAuthenticationFilter.MAX_ALLOWED_BODY_BYTES + 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> config.hmacAuthenticationFilterRegistration(Integer.MAX_VALUE - 1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void valorNaoNumericoNaoEhConvertidoEmSilencio() throws Exception {
        String resolved = resolveValueExpression(Map.of(PROPERTY, "abc"));

        assertThatThrownBy(() -> Integer.parseInt(resolved)).isInstanceOf(NumberFormatException.class);
    }

    /** Resolve a expressão real do @Value do parâmetro do bean contra um ambiente com as propriedades dadas. */
    private String resolveValueExpression(Map<String, Object> properties) throws Exception {
        Method method = HmacFilterConfig.class.getMethod("hmacAuthenticationFilterRegistration", int.class);
        Value annotation = method.getParameters()[0].getAnnotation(Value.class);
        assertThat(annotation).as("@Value no parâmetro do bean").isNotNull();

        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("teste", properties));
        return environment.resolveRequiredPlaceholders(annotation.value());
    }
}
