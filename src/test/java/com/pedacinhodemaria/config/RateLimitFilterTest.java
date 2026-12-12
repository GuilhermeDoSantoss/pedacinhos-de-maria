package com.pedacinhodemaria.config;

import com.pedacinhodemaria.testsupport.http.MutableClock;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * S38 P4 — RateLimitFilter com regras de limite pequeno (2/3/2) para exercitar o 429. Teste de
 * unidade: não prova o comportamento atrás do proxy do Render.
 */
class RateLimitFilterTest {

    private static final String ALLOWED_ORIGIN = "https://app.pedacinho.example";

    private final MutableClock clock = new MutableClock();
    private final RateLimitFilter filter = new RateLimitFilter(List.of(
            new RateLimitFilter.Rule("payment-create", "POST", Pattern.compile("^/api/v1/orders/([^/]+)/payment$"),
                    RateLimitFilter.ORDER_CODE_KEY, new FixedWindowRateLimiter(2, Duration.ofMinutes(1), 100, clock)),
            new RateLimitFilter.Rule("payment-status", "GET", Pattern.compile("^/api/v1/orders/([^/]+)/payment$"),
                    RateLimitFilter.ORDER_CODE_KEY, new FixedWindowRateLimiter(3, Duration.ofMinutes(1), 100, clock)),
            new RateLimitFilter.Rule("login", "POST", Pattern.compile("^/api/v1/auth/login$"),
                    RateLimitFilter.GLOBAL_KEY, new FixedWindowRateLimiter(2, Duration.ofMinutes(1), 1, clock))),
            new HttpErrorResponseWriter(List.of(ALLOWED_ORIGIN)));

    private record Result(MockHttpServletResponse response, boolean reachedController) {
    }

    private Result call(String method, String path) throws Exception {
        return call(new MockHttpServletRequest(method, path));
    }

    private Result call(MockHttpServletRequest request) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean reached = new AtomicBoolean();
        filter.doFilter(request, response, (req, res) -> reached.set(true));
        return new Result(response, reached.get());
    }

    @Test
    void requisicoesDentroDoLimiteChegamAoController() throws Exception {
        assertThat(call("POST", "/api/v1/orders/PM-AAAAA/payment").reachedController()).isTrue();
        assertThat(call("POST", "/api/v1/orders/PM-AAAAA/payment").reachedController()).isTrue();
    }

    @Test
    void acimaDoLimiteRetorna429ComRetryAfterEFormatoApiErrorSemChegarAoController() throws Exception {
        call("POST", "/api/v1/orders/PM-AAAAA/payment");
        call("POST", "/api/v1/orders/PM-AAAAA/payment");

        Result rejected = call("POST", "/api/v1/orders/PM-AAAAA/payment");

        assertThat(rejected.reachedController()).isFalse();
        assertThat(rejected.response().getStatus()).isEqualTo(429);
        assertThat(rejected.response().getHeader("Retry-After")).isEqualTo("60");
        assertThat(rejected.response().getContentAsString())
                .contains("\"status\":429")
                .contains("Too Many Requests")
                .contains("/api/v1/orders/PM-AAAAA/payment");
    }

    @Test
    void pedidosDistintosTemBaldesIndependentes() throws Exception {
        call("POST", "/api/v1/orders/PM-AAAAA/payment");
        call("POST", "/api/v1/orders/PM-AAAAA/payment");

        assertThat(call("POST", "/api/v1/orders/PM-BBBBB/payment").reachedController()).isTrue();
    }

    @Test
    void mesmoCodigoEmCaixaDiferenteCaiNoMesmoBalde() throws Exception {
        call("POST", "/api/v1/orders/PM-AAAAA/payment");
        call("POST", "/api/v1/orders/PM-AAAAA/payment");

        assertThat(call("POST", "/api/v1/orders/pm-aaaaa/payment").response().getStatus()).isEqualTo(429);
    }

    @Test
    void consultaDeStatusETemBaldeProprioIndependenteDaCriacao() throws Exception {
        call("POST", "/api/v1/orders/PM-AAAAA/payment");
        call("POST", "/api/v1/orders/PM-AAAAA/payment");

        assertThat(call("GET", "/api/v1/orders/PM-AAAAA/payment").reachedController()).isTrue();
    }

    @Test
    void cabecalhosDeIpForjadosNaoDaoAcessoAUmBaldeNovo() throws Exception {
        call("POST", "/api/v1/orders/PM-AAAAA/payment");
        call("POST", "/api/v1/orders/PM-AAAAA/payment");

        for (int i = 0; i < 20; i++) {
            MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/orders/PM-AAAAA/payment");
            request.addHeader("X-Forwarded-For", "10.0.0." + i);
            request.addHeader("X-Real-IP", "9.9.9." + i);
            request.setRemoteAddr("192.0.2." + i);

            assertThat(call(request).response().getStatus()).isEqualTo(429);
        }
    }

    @Test
    void loginUsaUmBaldeGlobalIndependenteDeQuemChama() throws Exception {
        assertThat(call("POST", "/api/v1/auth/login").reachedController()).isTrue();
        assertThat(call("POST", "/api/v1/auth/login").reachedController()).isTrue();

        assertThat(call("POST", "/api/v1/auth/login").response().getStatus()).isEqualTo(429);
    }

    @Test
    void voltaAAceitarDepoisQueAJanelaExpira() throws Exception {
        call("POST", "/api/v1/auth/login");
        call("POST", "/api/v1/auth/login");
        assertThat(call("POST", "/api/v1/auth/login").response().getStatus()).isEqualTo(429);

        clock.advance(Duration.ofMinutes(1));

        assertThat(call("POST", "/api/v1/auth/login").reachedController()).isTrue();
    }

    @Test
    void origemPermitidaRecebeCorsEExposeRetryAfterEOutraNaoRecebeNada() throws Exception {
        call("POST", "/api/v1/auth/login");
        call("POST", "/api/v1/auth/login");

        MockHttpServletRequest allowed = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        allowed.addHeader("Origin", ALLOWED_ORIGIN);
        MockHttpServletResponse allowedResponse = call(allowed).response();

        MockHttpServletRequest foreign = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        foreign.addHeader("Origin", "https://evil.example");
        MockHttpServletResponse foreignResponse = call(foreign).response();

        assertThat(allowedResponse.getHeader("Access-Control-Allow-Origin")).isEqualTo(ALLOWED_ORIGIN);
        assertThat(allowedResponse.getHeader("Access-Control-Expose-Headers")).isEqualTo("Retry-After");
        assertThat(foreignResponse.getStatus()).isEqualTo(429);
        assertThat(foreignResponse.getHeader("Access-Control-Allow-Origin")).isNull();
    }

    @Test
    void preflightOptionsNuncaELimitado() throws Exception {
        for (int i = 0; i < 20; i++) {
            assertThat(call("OPTIONS", "/api/v1/auth/login").reachedController()).isTrue();
        }
    }

    @Test
    void endpointInternoDoConsumerENuncaLimitado() throws Exception {
        for (int i = 0; i < 100; i++) {
            Result result = call("POST", "/internal/payments/pay-1/events");
            assertThat(result.reachedController()).isTrue();
            assertThat(result.response().getStatus()).isEqualTo(200);
        }
    }

    @Test
    void rotasSemRegraNaoSaoLimitadasInclusiveCriacaoEConsultaDePedido() throws Exception {
        for (int i = 0; i < 100; i++) {
            assertThat(call("POST", "/api/v1/orders").reachedController()).isTrue();
            assertThat(call("GET", "/api/v1/orders/PM-AAAAA").reachedController()).isTrue();
            assertThat(call("GET", "/api/v1/menu").reachedController()).isTrue();
        }
    }
}
