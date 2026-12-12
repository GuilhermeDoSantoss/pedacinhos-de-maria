package com.pedacinhodemaria.config;

import com.pedacinhodemaria.testsupport.http.ProbeRequest;
import com.pedacinhodemaria.testsupport.http.RepeatingStream;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.PropertyPlaceholderAutoConfiguration;
import org.springframework.boot.autoconfigure.security.SecurityProperties;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.core.Ordered;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * S38 P4.1 — registro REAL dos filtros num contexto Spring mínimo (ApplicationContextRunner): só as
 * classes de configuração dos filtros, o Clock e os beans de que elas dependem. Não é @SpringBootTest
 * nem @WebMvcTest, não carrega a aplicação, o MongoDB, o Spring Security completo nem a AWS.
 *
 * Prova o que os testes de chamada direta não provam: instanciação dos beans pelo container,
 * resolução estrita de @Value (PropertyPlaceholderAutoConfiguration, igual à do Spring Boot), lista
 * de origens CORS vinda de texto separado por vírgula, valores padrão, valores personalizados,
 * fail-fast com configuração inválida e a posição dos filtros antes do Spring Security.
 *
 * Não prova a integração com a cadeia COMPLETA do Spring Security: isso exigiria carregar o
 * SecurityConfig e suas dependências (repositórios MongoDB) — fica para o CI/homologação.
 */
class HttpProtectionFilterContextTest {

    private static final String SECRET = "app.internal.payment-events-hmac-secret=context-test-secret-0123456789abcdef";
    private static final String ORIGINS = "app.cors.allowed-origins=https://app.pedacinho.example,https://admin.pedacinho.example";

    private ApplicationContextRunner baseRunner() {
        return new ApplicationContextRunner()
                // Mesmo ConversionService que o Spring Boot instala na aplicação real: é ele que separa
                // "a,b" em List<String> nos @Value (sem ele, o contexto puro entregaria um único item).
                .withInitializer(context -> context.getBeanFactory()
                        .setConversionService(ApplicationConversionService.getSharedInstance()))
                .withConfiguration(AutoConfigurations.of(PropertyPlaceholderAutoConfiguration.class))
                .withUserConfiguration(ClockConfig.class, HttpProtectionFilterConfig.class, HmacFilterConfig.class,
                        WarmupFilterConfig.class, HmacSignatureVerifier.class, TrafficReadinessGate.class);
    }

    private ApplicationContextRunner runner() {
        return baseRunner().withPropertyValues(ORIGINS, SECRET);
    }

    @SuppressWarnings("unchecked")
    private static <F extends Filter> FilterRegistrationBean<F> registrationOf(AssertableApplicationContext context,
                                                                                Class<F> type) {
        return context.getBeansOfType(FilterRegistrationBean.class).values().stream()
                .filter(registration -> type.isInstance(registration.getFilter()))
                .map(registration -> (FilterRegistrationBean<F>) registration)
                .findFirst()
                .orElseThrow(() -> new AssertionError("sem registro para " + type.getSimpleName()));
    }

    private static int firstRejection(Filter filter, String method, String path, int attempts) throws Exception {
        for (int i = 1; i <= attempts; i++) {
            MockHttpServletResponse response = new MockHttpServletResponse();
            filter.doFilter(new MockHttpServletRequest(method, path), response, (req, res) -> { });
            if (response.getStatus() == 429) {
                return i;
            }
        }
        return 0;
    }

    @Test
    void beansReaisTemClockOrdemEPadroesDeUrlEsperadosEFicamAntesDoSpringSecurity() {
        runner().run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(Clock.class);

            FilterRegistrationBean<WarmupGateFilter> warmup = registrationOf(context, WarmupGateFilter.class);
            FilterRegistrationBean<HmacAuthenticationFilter> hmac = registrationOf(context, HmacAuthenticationFilter.class);
            FilterRegistrationBean<LoginRateLimitFilter> login = registrationOf(context, LoginRateLimitFilter.class);
            FilterRegistrationBean<RateLimitFilter> rate = registrationOf(context, RateLimitFilter.class);
            FilterRegistrationBean<RequestBodyLimitFilter> body = registrationOf(context, RequestBodyLimitFilter.class);

            assertThat(warmup.getOrder()).isEqualTo(Ordered.HIGHEST_PRECEDENCE);
            assertThat(hmac.getOrder()).isEqualTo(Ordered.HIGHEST_PRECEDENCE + 1);
            assertThat(login.getOrder()).isEqualTo(Ordered.HIGHEST_PRECEDENCE + 1);
            assertThat(rate.getOrder()).isEqualTo(Ordered.HIGHEST_PRECEDENCE + 2);
            assertThat(body.getOrder()).isEqualTo(Ordered.HIGHEST_PRECEDENCE + 3);

            assertThat(hmac.getUrlPatterns()).containsExactly("/internal/payments/*");
            assertThat(login.getUrlPatterns()).containsExactly("/api/v1/auth/login");
            assertThat(rate.getUrlPatterns()).containsExactly("/api/*");
            assertThat(body.getUrlPatterns()).containsExactly("/api/*");

            // o servlet filter do Spring Security é registrado com SecurityProperties.DEFAULT_FILTER_ORDER:
            // todos os nossos rodam ANTES dele (e, portanto, antes do CorsFilter que existe dentro dele)
            for (FilterRegistrationBean<?> registration : List.of(warmup, hmac, login, rate, body)) {
                assertThat(registration.getOrder()).isLessThan(SecurityProperties.DEFAULT_FILTER_ORDER);
            }
        });
    }

    @Test
    void rotasInternasNaoSaoAfetadasPelosFiltrosDeApi() {
        runner().run(context -> {
            RateLimitFilter rate = registrationOf(context, RateLimitFilter.class).getFilter();
            RequestBodyLimitFilter body = registrationOf(context, RequestBodyLimitFilter.class).getFilter();

            assertThat(firstRejection(rate, "POST", "/internal/payments/pay-1/events", 300)).isZero();

            boolean[] reached = {false};
            ProbeRequest huge = new ProbeRequest("POST", "/internal/payments/pay-1/events",
                    RepeatingStream.ofSize(5_000_000), 5_000_000);
            MockHttpServletResponse response = new MockHttpServletResponse();
            body.doFilter(huge, response, (req, res) -> reached[0] = true);
            assertThat(reached[0]).isTrue();
            assertThat(response.getStatus()).isEqualTo(200);
        });
    }

    @Test
    void valoresPadraoSaoAplicadosQuandoNenhumaPropriedadeOpcionalEDefinida() {
        runner().run(context -> {
            RateLimitFilter rate = registrationOf(context, RateLimitFilter.class).getFilter();
            LoginRateLimitFilter login = registrationOf(context, LoginRateLimitFilter.class).getFilter();

            assertThat(firstRejection(rate, "POST", "/api/v1/orders/PM-AAAAA/payment", 100)).isEqualTo(7);
            assertThat(firstRejection(rate, "GET", "/api/v1/orders/PM-AAAAA/payment", 200)).isEqualTo(61);
            assertThat(firstRejection(rate, "POST", "/api/v1/auth/register", 100)).isEqualTo(11);
            assertThat(firstRejection(rate, "POST", "/api/v1/auth/login", 100)).isEqualTo(31);

            byte[] body = "{\"email\":\"staff@x.com\",\"password\":\"x\"}".getBytes(StandardCharsets.UTF_8);
            int rejectedAt = 0;
            for (int i = 1; i <= 30 && rejectedAt == 0; i++) {
                MockHttpServletResponse response = new MockHttpServletResponse();
                login.doFilter(new ProbeRequest("POST", "/api/v1/auth/login", new ByteArrayInputStream(body), body.length),
                        response, (req, res) -> { });
                if (response.getStatus() == 429) {
                    rejectedAt = i;
                }
            }
            assertThat(rejectedAt).as("padrão: 10 tentativas por e-mail por minuto").isEqualTo(11);
        });
    }

    @Test
    void propriedadesPersonalizadasSaoResolvidasEAplicadas() {
        runner().withPropertyValues(
                "app.http.rate-limit.payment-create-per-minute=2",
                "app.http.rate-limit.login-per-minute=5",
                "app.http.login-guard.per-email-per-minute=3").run(context -> {
            RateLimitFilter rate = registrationOf(context, RateLimitFilter.class).getFilter();
            LoginRateLimitFilter login = registrationOf(context, LoginRateLimitFilter.class).getFilter();

            assertThat(firstRejection(rate, "POST", "/api/v1/orders/PM-AAAAA/payment", 50)).isEqualTo(3);
            assertThat(firstRejection(rate, "POST", "/api/v1/auth/login", 50)).isEqualTo(6);

            byte[] body = "{\"email\":\"staff@x.com\",\"password\":\"x\"}".getBytes(StandardCharsets.UTF_8);
            int rejectedAt = 0;
            for (int i = 1; i <= 20 && rejectedAt == 0; i++) {
                MockHttpServletResponse response = new MockHttpServletResponse();
                login.doFilter(new ProbeRequest("POST", "/api/v1/auth/login", new ByteArrayInputStream(body), body.length),
                        response, (req, res) -> { });
                if (response.getStatus() == 429) {
                    rejectedAt = i;
                }
            }
            assertThat(rejectedAt).isEqualTo(4);
        });
    }

    @Test
    void interruptoresDeConfiguracaoDesligamCadaRegistro() {
        runner().withPropertyValues(
                "app.http.rate-limit.enabled=false",
                "app.http.login-guard.enabled=false",
                "app.http.body-limit.enabled=false").run(context -> {
            assertThat(registrationOf(context, RateLimitFilter.class).isEnabled()).isFalse();
            assertThat(registrationOf(context, LoginRateLimitFilter.class).isEnabled()).isFalse();
            assertThat(registrationOf(context, RequestBodyLimitFilter.class).isEnabled()).isFalse();
            assertThat(registrationOf(context, HmacAuthenticationFilter.class).isEnabled()).isTrue();
        });
    }

    @Test
    void configuracaoInvalidaFalhaNaInicializacaoEmVezDeDesativarAProtecao() {
        List<String> invalid = List.of(
                "app.http.rate-limit.login-per-minute=0",
                "app.http.rate-limit.login-per-minute=-1",
                "app.http.rate-limit.login-per-minute=10001",
                "app.http.rate-limit.login-per-minute=abc",
                "app.http.rate-limit.register-per-minute=0",
                "app.http.rate-limit.payment-create-per-minute=0",
                "app.http.rate-limit.payment-status-per-minute=10001",
                "app.http.rate-limit.max-tracked-keys=0",
                "app.http.rate-limit.max-tracked-keys=100001",
                "app.http.login-guard.per-email-per-minute=0",
                "app.http.login-guard.max-tracked-emails=0",
                "app.http.login-guard.known-account-ttl-hours=0",
                "app.http.login-guard.known-account-ttl-hours=169",
                "app.http.login-guard.max-known-accounts=0",
                "app.http.login-guard.max-known-accounts=10001",
                "app.internal.payment-events-max-body-bytes=0",
                "app.internal.payment-events-max-body-bytes=262145");

        for (String property : invalid) {
            runner().withPropertyValues(property).run(context -> assertThat(context).as(property).hasFailed());
        }
    }

    @Test
    void valoresNasBordasDaFaixaSaoAceitos() {
        runner().withPropertyValues(
                "app.http.rate-limit.login-per-minute=1",
                "app.http.rate-limit.max-tracked-keys=100000",
                "app.http.login-guard.known-account-ttl-hours=168",
                "app.internal.payment-events-max-body-bytes=262144").run(context ->
                assertThat(context).hasNotFailed());
    }

    @Test
    void semAListaDeOrigensCorsAInicializacaoFalhaComoNoSecurityConfig() {
        baseRunner().withPropertyValues(SECRET).run(context -> assertThat(context).hasFailed());
    }

    @Test
    void respostaDe429TemCorsParaCadaOrigemDaListaSeparadaPorVirgulaENenhumaParaAsDemais() {
        runner().run(context -> {
            RateLimitFilter rate = registrationOf(context, RateLimitFilter.class).getFilter();
            for (int i = 0; i < 6; i++) {
                rate.doFilter(new MockHttpServletRequest("POST", "/api/v1/orders/PM-CORS/payment"),
                        new MockHttpServletResponse(), (req, res) -> { });
            }

            assertThat(rejectedWithOrigin(rate, "https://app.pedacinho.example").getHeader("Access-Control-Allow-Origin"))
                    .isEqualTo("https://app.pedacinho.example");
            assertThat(rejectedWithOrigin(rate, "https://admin.pedacinho.example").getHeader("Access-Control-Allow-Origin"))
                    .isEqualTo("https://admin.pedacinho.example");
            MockHttpServletResponse foreign = rejectedWithOrigin(rate, "https://evil.example");
            assertThat(foreign.getStatus()).isEqualTo(429);
            assertThat(foreign.getHeader("Access-Control-Allow-Origin")).isNull();
        });
    }

    @Test
    void filtroHmacDoContextoAplicaOTetoPadraoDe64KiB() {
        runner().run(context -> {
            HmacAuthenticationFilter hmac = registrationOf(context, HmacAuthenticationFilter.class).getFilter();
            ProbeRequest request = new ProbeRequest("POST", "/internal/payments/pay-1/events",
                    RepeatingStream.ofSize(70_000), 70_000)
                    .header("X-Timestamp", "1").header("X-Signature", "qualquer");
            MockHttpServletResponse response = new MockHttpServletResponse();

            hmac.doFilter(request, response, (req, res) -> { });

            assertThat(response.getStatus()).isEqualTo(413);
            assertThat(request.bytesServed()).isZero();
        });
    }

    private static MockHttpServletResponse rejectedWithOrigin(RateLimitFilter rate, String origin) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/orders/PM-CORS/payment");
        request.addHeader("Origin", origin);
        MockHttpServletResponse response = new MockHttpServletResponse();
        rate.doFilter(request, response, (req, res) -> { });
        return response;
    }
}
