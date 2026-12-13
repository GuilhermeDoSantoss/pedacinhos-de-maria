package com.pedacinhodemaria.config;

import com.pedacinhodemaria.testsupport.http.MutableClock;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Os limites de taxa e de corpo decidem pelo caminho da requisição. O Spring MVC roteia pelo caminho DECODIFICADO
 * e a busca do pedido diferencia maiúsculas de minúsculas; os filtros precisam enxergar o mesmo caminho que o
 * controller, senão uma variação de escrita da mesma rota passa sem limite ou zera o contador de outro pedido.
 */
class RateLimitPathEvasionTest {

    private static final Pattern PAYMENT = Pattern.compile("^/api/v1/orders/([^/]+)/payment$");

    private final MutableClock clock = new MutableClock();
    private final HttpErrorResponseWriter writer = new HttpErrorResponseWriter(List.of());

    @RestController
    static class LoginProbe {
        @PostMapping("/api/v1/auth/login")
        String login() {
            return "ok";
        }
    }

    /** Premissa do problema: o Spring MVC entrega /auth/logi%6E ao mesmo controller de /auth/login. */
    @Test
    void springRoutesThePercentEncodedPathToTheSameController() throws Exception {
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new LoginProbe()).build();

        mvc.perform(post(URI.create("/api/v1/auth/logi%6E"))).andExpect(status().isOk());
    }

    @Test
    void theFiltersSeeTheDecodedPath() {
        assertThat(RequestPaths.of(new MockHttpServletRequest("POST", "/api/v1/auth/logi%6E")))
                .isEqualTo("/api/v1/auth/login");
        assertThat(RequestPaths.of(new MockHttpServletRequest("POST", "/api/v1/orders/PM-AAAA%41/payment")))
                .isEqualTo("/api/v1/orders/PM-AAAAA/payment");
        assertThat(RequestPaths.of(new MockHttpServletRequest("POST", "/api/v1/auth/login")))
                .isEqualTo("/api/v1/auth/login");
    }

    @Test
    void aMalformedEscapeNeverBreaksTheFilterAndIsNotTreatedAsAKnownRoute() {
        assertThat(RequestPaths.of(new MockHttpServletRequest("POST", "/api/v1/auth/logi%ZZ")))
                .isEqualTo("/api/v1/auth/logi%ZZ");
    }

    @Test
    void thePercentEncodedLoginIsCountedByTheGlobalLoginCeiling() throws Exception {
        RateLimitFilter rate = new RateLimitFilter(List.of(new RateLimitFilter.Rule("login", "POST",
                Pattern.compile("^/api/v1/auth/login$"), RateLimitFilter.GLOBAL_KEY,
                new FixedWindowRateLimiter(2, Duration.ofMinutes(1), 1, clock))), writer);

        assertThat(call(rate, "POST", "/api/v1/auth/login", 200)).isEqualTo(200);
        assertThat(call(rate, "POST", "/api/v1/auth/logi%6E", 200)).isEqualTo(200);
        assertThat(call(rate, "POST", "/api/v1/auth/%6Cogin", 200)).as("terceira tentativa, outra grafia").isEqualTo(429);
    }

    @Test
    void thePercentEncodedLoginIsCountedByThePerEmailGuard() throws Exception {
        LoginRateLimitFilter login = new LoginRateLimitFilter(
                new FixedWindowRateLimiter(2, Duration.ofMinutes(1), 100, clock),
                new RecentSuccessRegistry(clock, Duration.ofHours(24), 10), writer);
        AtomicInteger controllerCalls = new AtomicInteger();

        int last = 0;
        for (String path : new String[]{"/api/v1/auth/login", "/api/v1/auth/logi%6E", "/api/v1/auth/l%6Fgin"}) {
            MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
            request.setContentType("application/json");
            request.setContent("{\"email\":\"staff@x.com\",\"password\":\"errada\"}".getBytes(StandardCharsets.UTF_8));
            MockHttpServletResponse response = new MockHttpServletResponse();
            login.doFilter(request, response, (req, res) -> {
                controllerCalls.incrementAndGet();
                ((HttpServletResponse) res).setStatus(401);
            });
            last = response.getStatus();
        }

        assertThat(last).as("terceira tentativa do mesmo e-mail, com outra grafia do caminho").isEqualTo(429);
        assertThat(controllerCalls).hasValue(2);
    }

    @Test
    void aPercentEncodedOrderCodeSharesTheBucketOfTheRealOrder() throws Exception {
        RateLimitFilter rate = paymentFilter(2);

        assertThat(call(rate, "POST", "/api/v1/orders/PM-AAAAA/payment", 200)).isEqualTo(200);
        assertThat(call(rate, "POST", "/api/v1/orders/PM-AAAA%41/payment", 200)).isEqualTo(200);
        assertThat(call(rate, "POST", "/api/v1/orders/%50M-AAAAA/payment", 200)).isEqualTo(429);
    }

    /** A busca do pedido diferencia maiúsculas: pm-aaaaa não existe (404) e não pode liberar a vaga de PM-AAAAA. */
    @Test
    void aNotFoundCaseVariantNeverResetsTheCounterOfTheRealOrder() throws Exception {
        RateLimitFilter rate = paymentFilter(2);
        assertThat(call(rate, "POST", "/api/v1/orders/PM-AAAAA/payment", 200)).isEqualTo(200);

        assertThat(call(rate, "POST", "/api/v1/orders/pm-aaaaa/payment", 404)).isEqualTo(404);

        assertThat(call(rate, "POST", "/api/v1/orders/PM-AAAAA/payment", 200)).isEqualTo(200);
        assertThat(call(rate, "POST", "/api/v1/orders/PM-AAAAA/payment", 200))
                .as("a primeira chamada continua contada: o pedido real chegou ao limite").isEqualTo(429);
    }

    /** Preserva o comportamento desejado: um código inexistente não ocupa vaga rastreada. */
    @Test
    void anUnknownCodeStillReleasesItsOwnSlot() throws Exception {
        FixedWindowRateLimiter limiter = new FixedWindowRateLimiter(2, Duration.ofMinutes(1), 100, clock);
        RateLimitFilter rate = new RateLimitFilter(List.of(new RateLimitFilter.Rule("payment-create", "POST", PAYMENT,
                RateLimitFilter.ORDER_CODE_KEY, limiter, true)), writer);

        call(rate, "POST", "/api/v1/orders/PM-NAOEXISTE/payment", 404);

        assertThat(limiter.trackedKeys()).isZero();
    }

    private RateLimitFilter paymentFilter(int perMinute) {
        return new RateLimitFilter(List.of(new RateLimitFilter.Rule("payment-create", "POST", PAYMENT,
                RateLimitFilter.ORDER_CODE_KEY, new FixedWindowRateLimiter(perMinute, Duration.ofMinutes(1), 100, clock),
                true)), writer);
    }

    private int call(RateLimitFilter filter, String method, String path, int controllerStatus) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest(method, path), response,
                (req, res) -> ((HttpServletResponse) res).setStatus(controllerStatus));
        return response.getStatus();
    }
}
