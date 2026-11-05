package com.pedacinhodemaria.config;

import com.pedacinhodemaria.testsupport.http.MutableClock;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.time.Duration;
import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * S38 P4.1 — liberação de chaves inúteis (404), faixa reservada e política com o mapa cheio, no
 * RateLimitFilter. Os testes existentes do filtro não foram alterados.
 */
class RateLimitFilterAdmissionTest {

    private static final Pattern PAYMENT = Pattern.compile("^/api/v1/orders/([^/]+)/payment$");

    private final MutableClock clock = new MutableClock();
    private final HttpErrorResponseWriter writer = new HttpErrorResponseWriter(List.of());

    private RateLimitFilter filterWith(FixedWindowRateLimiter limiter, boolean releaseOnNotFound) {
        return new RateLimitFilter(List.of(new RateLimitFilter.Rule("pay", "GET", PAYMENT,
                RateLimitFilter.ORDER_CODE_KEY, limiter, releaseOnNotFound)), writer);
    }

    private int call(RateLimitFilter filter, String orderCode, int controllerStatus) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest("GET", "/api/v1/orders/" + orderCode + "/payment"), response,
                (req, res) -> ((HttpServletResponse) res).setStatus(controllerStatus));
        return response.getStatus();
    }

    @Test
    void codigosInexistentesRespondem404ENaoOcupamVagasNemFazemOMapaTransbordar() throws Exception {
        FixedWindowRateLimiter limiter = new FixedWindowRateLimiter(2, Duration.ofMinutes(1), 3, clock);
        RateLimitFilter filter = filterWith(limiter, true);

        for (int i = 0; i < 100; i++) {
            assertThat(call(filter, "LIXO" + i, 404)).isEqualTo(404);
        }

        assertThat(limiter.trackedKeys()).isZero();
        assertThat(limiter.untrackedRequests()).isZero();
    }

    @Test
    void codigoValidoContinuaComSeuLimiteIndividualMesmoDepoisDeUmFloodDeCodigosInexistentes() throws Exception {
        FixedWindowRateLimiter limiter = new FixedWindowRateLimiter(2, Duration.ofMinutes(1), 3, clock);
        RateLimitFilter filter = filterWith(limiter, true);
        for (int i = 0; i < 200; i++) {
            call(filter, "LIXO" + i, 404);
        }

        assertThat(call(filter, "PM-VALIDO", 200)).isEqualTo(200);
        assertThat(call(filter, "PM-VALIDO", 200)).isEqualTo(200);
        assertThat(call(filter, "PM-VALIDO", 200)).as("3ª consulta do mesmo pedido").isEqualTo(429);
        assertThat(limiter.untrackedRequests()).isZero();
    }

    @Test
    void semALiberacaoOsCodigosInexistentesEncheriamOMapa() throws Exception {
        FixedWindowRateLimiter limiter = new FixedWindowRateLimiter(2, Duration.ofMinutes(1), 3, clock);
        RateLimitFilter filter = filterWith(limiter, false);

        for (int i = 0; i < 100; i++) {
            call(filter, "LIXO" + i, 404);
        }

        assertThat(limiter.trackedKeys()).isEqualTo(3);
        assertThat(limiter.untrackedRequests()).isEqualTo(97);
    }

    @Test
    void floodDeCodigosValidosComMapaCheioTemPassagemLimitadaEMedida() throws Exception {
        FixedWindowRateLimiter limiter = new FixedWindowRateLimiter(2, Duration.ofMinutes(1), 3, clock);
        RateLimitFilter filter = filterWith(limiter, true);

        int passed = 0;
        for (int i = 0; i < 1000; i++) {
            if (call(filter, "PM-" + i, 200) == 200) {
                passed++;
            }
        }

        // 3 chaves rastreadas (a 1ª requisição de cada uma) + 20 do balde de overflow (10 x limite 2) = 23
        assertThat(passed).isEqualTo(23);
        assertThat(limiter.trackedKeys()).isEqualTo(3);
        assertThat(limiter.untrackedRequests()).isEqualTo(997);
        assertThat(limiter.overflowRejected()).isEqualTo(977);
    }

    @Test
    void requisicaoJaAdmitidaPorUmGuardaMaisEspecificoDispensaAsRegras() throws Exception {
        FixedWindowRateLimiter limiter = new FixedWindowRateLimiter(1, Duration.ofMinutes(1), 10, clock);
        RateLimitFilter filter = filterWith(limiter, false);
        call(filter, "PM-1", 200);
        assertThat(call(filter, "PM-1", 200)).isEqualTo(429);

        MockHttpServletRequest admitted = new MockHttpServletRequest("GET", "/api/v1/orders/PM-1/payment");
        admitted.setAttribute(RateLimitFilter.ALREADY_ADMITTED_ATTRIBUTE, Boolean.TRUE);
        MockHttpServletResponse response = new MockHttpServletResponse();
        boolean[] reached = {false};
        filter.doFilter(admitted, response, (req, res) -> reached[0] = true);

        assertThat(reached[0]).isTrue();
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    void clienteNaoConsegueDefinirOAtributoDeAdmissaoPorCabecalho() throws Exception {
        FixedWindowRateLimiter limiter = new FixedWindowRateLimiter(1, Duration.ofMinutes(1), 10, clock);
        RateLimitFilter filter = filterWith(limiter, false);
        call(filter, "PM-1", 200);

        MockHttpServletRequest forged = new MockHttpServletRequest("GET", "/api/v1/orders/PM-1/payment");
        forged.addHeader(RateLimitFilter.ALREADY_ADMITTED_ATTRIBUTE, "true");
        forged.addParameter(RateLimitFilter.ALREADY_ADMITTED_ATTRIBUTE, "true");
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(forged, response, (req, res) -> { });

        assertThat(response.getStatus()).as("cabeçalho e parâmetro não equivalem a atributo do servidor").isEqualTo(429);
    }
}
