package com.pedacinhodemaria.config;

import com.pedacinhodemaria.testsupport.http.MutableClock;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.core.Ordered;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.lang.reflect.Method;
import java.time.Clock;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * S38 P4 — fiação e valores padrão de HttpProtectionFilterConfig. Sem contexto Spring: os beans
 * são chamados diretamente e as expressões REAIS dos @Value são resolvidas por um StandardEnvironment.
 */
class HttpProtectionFilterConfigTest {

    private final HttpProtectionFilterConfig config = new HttpProtectionFilterConfig();
    private final List<String> origins = List.of("https://app.pedacinho.example");

    @Test
    void registrosCobremSomenteApiEFicamDepoisDoWarmupEDoHmac() {
        FilterRegistrationBean<RateLimitFilter> rate = config.rateLimitFilterRegistration(
                Clock.systemUTC(), origins, true, 30, 10, 6, 60, 10_000);
        FilterRegistrationBean<RequestBodyLimitFilter> body = config.requestBodyLimitFilterRegistration(origins, true);
        int warmup = new WarmupFilterConfig(new TrafficReadinessGate()).warmupGateFilterRegistration().getOrder();
        int hmac = new HmacFilterConfig(new HmacSignatureVerifier("test-secret-config"))
                .hmacAuthenticationFilterRegistration(HmacAuthenticationFilter.DEFAULT_MAX_BODY_BYTES).getOrder();

        assertThat(rate.getUrlPatterns()).containsExactly("/api/*");
        assertThat(body.getUrlPatterns()).containsExactly("/api/*");
        assertThat(warmup).isEqualTo(Ordered.HIGHEST_PRECEDENCE);
        assertThat(hmac).isEqualTo(Ordered.HIGHEST_PRECEDENCE + 1);
        assertThat(rate.getOrder()).isEqualTo(Ordered.HIGHEST_PRECEDENCE + 2);
        assertThat(body.getOrder()).isEqualTo(Ordered.HIGHEST_PRECEDENCE + 3);
        assertThat(warmup).isLessThan(hmac);
        assertThat(hmac).isLessThan(rate.getOrder());
        assertThat(rate.getOrder()).isLessThan(body.getOrder());
    }

    @Test
    void interruptoresDeConfiguracaoDesligamCadaFiltro() {
        assertThat(config.rateLimitFilterRegistration(Clock.systemUTC(), origins, false, 30, 10, 6, 60, 10_000)
                .isEnabled()).isFalse();
        assertThat(config.requestBodyLimitFilterRegistration(origins, false).isEnabled()).isFalse();
    }

    @Test
    void valoresPadraoDasPropriedadesOpcionaisSaoOsDocumentados() throws Exception {
        Method rate = beanMethod("rateLimitFilterRegistration");
        Method body = beanMethod("requestBodyLimitFilterRegistration");

        assertThat(resolve(rate, 2, Map.of())).isEqualTo("true");
        assertThat(resolve(rate, 3, Map.of())).isEqualTo("30");
        assertThat(resolve(rate, 4, Map.of())).isEqualTo("10");
        assertThat(resolve(rate, 5, Map.of())).isEqualTo("6");
        assertThat(resolve(rate, 6, Map.of())).isEqualTo("60");
        assertThat(resolve(rate, 7, Map.of())).isEqualTo("10000");
        assertThat(resolve(body, 1, Map.of())).isEqualTo("true");
    }

    @Test
    void valorPersonalizadoEResolvidoEAplicadoAoLimitador() throws Exception {
        Method rate = beanMethod("rateLimitFilterRegistration");
        int login = Integer.parseInt(resolve(rate, 3, Map.of("app.http.rate-limit.login-per-minute", "2")));

        RateLimitFilter filter = config.rateLimitFilterRegistration(
                new MutableClock(), origins, true, login, 10, 6, 60, 10_000).getFilter();

        assertThat(statusOf(filter, "POST", "/api/v1/auth/login")).isEqualTo(200);
        assertThat(statusOf(filter, "POST", "/api/v1/auth/login")).isEqualTo(200);
        assertThat(statusOf(filter, "POST", "/api/v1/auth/login")).isEqualTo(429);
    }

    @Test
    void origensCorsSaoObrigatoriasComoNoSecurityConfig() throws Exception {
        Method rate = beanMethod("rateLimitFilterRegistration");

        assertThatThrownBy(() -> resolve(rate, 1, Map.of())).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void valoresForaDaFaixaFalhamNaInicializacaoEmVezDeDesativarAProtecao() {
        Clock clock = Clock.systemUTC();
        int max = HttpProtectionFilterConfig.MAX_PER_MINUTE_ALLOWED;

        assertThatThrownBy(() -> config.rateLimitFilterRegistration(clock, origins, true, 0, 10, 6, 60, 10_000))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> config.rateLimitFilterRegistration(clock, origins, true, 30, -1, 6, 60, 10_000))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> config.rateLimitFilterRegistration(clock, origins, true, 30, 10, max + 1, 60, 10_000))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> config.rateLimitFilterRegistration(clock, origins, true, 30, 10, 6, 0, 10_000))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> config.rateLimitFilterRegistration(clock, origins, true, 30, 10, 6, 60, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> config.rateLimitFilterRegistration(
                clock, origins, true, 30, 10, 6, 60, HttpProtectionFilterConfig.MAX_TRACKED_KEYS_ALLOWED + 1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void limitesAceitosNasBordasDaFaixa() {
        Clock clock = Clock.systemUTC();
        int max = HttpProtectionFilterConfig.MAX_PER_MINUTE_ALLOWED;

        config.rateLimitFilterRegistration(clock, origins, true, 1, 1, 1, 1, 1);
        config.rateLimitFilterRegistration(clock, origins, true, max, max, max, max,
                HttpProtectionFilterConfig.MAX_TRACKED_KEYS_ALLOWED);
    }

    @Test
    void regrasPadraoLimitamExatamenteOsQuatroEndpointsJustificados() throws Exception {
        MutableClock clock = new MutableClock();
        RateLimitFilter filter = new RateLimitFilter(
                HttpProtectionFilterConfig.rateLimitRules(clock, 30, 10, 6, 60, 10_000),
                new HttpErrorResponseWriter(origins));

        assertThat(firstRejectedAttempt(filter, "POST", "/api/v1/orders/PM-AAAAA/payment", 100)).isEqualTo(7);
        assertThat(firstRejectedAttempt(filter, "GET", "/api/v1/orders/PM-AAAAA/payment", 200)).isEqualTo(61);
        assertThat(firstRejectedAttempt(filter, "POST", "/api/v1/auth/login", 100)).isEqualTo(31);
        assertThat(firstRejectedAttempt(filter, "POST", "/api/v1/auth/register", 100)).isEqualTo(11);

        // decisões de NÃO limitar: nenhuma das chamadas abaixo recebe 429
        assertThat(firstRejectedAttempt(filter, "POST", "/api/v1/orders", 500)).isZero();
        assertThat(firstRejectedAttempt(filter, "GET", "/api/v1/orders/PM-AAAAA", 500)).isZero();
        assertThat(firstRejectedAttempt(filter, "POST", "/internal/payments/pay-1/events", 500)).isZero();
        assertThat(firstRejectedAttempt(filter, "POST", "/api/v1/orders/PM-AAAAA/whatsapp-ready-message", 500)).isZero();
    }

    // ---- apoio ----------------------------------------------------------------

    /** Número da primeira tentativa que recebeu 429 (1 = primeira), ou 0 se nenhuma das tentativas foi limitada. */
    private int firstRejectedAttempt(RateLimitFilter filter, String method, String path, int attempts) throws Exception {
        for (int i = 1; i <= attempts; i++) {
            if (statusOf(filter, method, path) == 429) {
                return i;
            }
        }
        return 0;
    }

    private int statusOf(RateLimitFilter filter, String method, String path) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest(method, path), response, (req, res) -> { });
        return response.getStatus();
    }

    private Method beanMethod(String name) {
        return Arrays.stream(HttpProtectionFilterConfig.class.getMethods())
                .filter(method -> method.getName().equals(name))
                .findFirst()
                .orElseThrow();
    }

    private String resolve(Method method, int parameterIndex, Map<String, Object> properties) {
        Value annotation = method.getParameters()[parameterIndex].getAnnotation(Value.class);
        assertThat(annotation).as("@Value no parâmetro %d de %s", parameterIndex, method.getName()).isNotNull();
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("teste", properties));
        return environment.resolveRequiredPlaceholders(annotation.value());
    }
}
