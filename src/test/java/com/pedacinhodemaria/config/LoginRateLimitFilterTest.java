package com.pedacinhodemaria.config;

import com.pedacinhodemaria.testsupport.http.MutableClock;
import com.pedacinhodemaria.testsupport.http.ProbeRequest;
import com.pedacinhodemaria.testsupport.http.RepeatingStream;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * S38 P4.1 — política de proteção do login (por identidade declarada, teto global e faixa reservada).
 * Encadeia o LoginRateLimitFilter real com o RateLimitFilter real (regra "login" = teto global) e um
 * "controller" que devolve 200 para a senha "ok" e 401 para qualquer outra. O relógio é controlado.
 *
 * Os cenários de abuso afirmam também as LIMITAÇÕES documentadas (conta ainda desconhecida recebe 429
 * durante um ataque): elas fazem parte do contrato, não são defeitos escondidos.
 */
class LoginRateLimitFilterTest {

    private static final String LOGIN = "/api/v1/auth/login";
    private static final String ORIGIN = "https://app.pedacinho.example";

    private final MutableClock clock = new MutableClock();
    private final HttpErrorResponseWriter writer = new HttpErrorResponseWriter(List.of(ORIGIN));

    private LoginRateLimitFilter login;
    private RateLimitFilter rate;
    private int controllerCalls;
    private byte[] lastBody;

    private final FilterChain controller = (req, res) -> {
        controllerCalls++;
        lastBody = req.getInputStream().readAllBytes();
        ((HttpServletResponse) res).setStatus(
                new String(lastBody, StandardCharsets.UTF_8).contains("\"password\":\"ok\"") ? 200 : 401);
    };

    /** perEmail = tentativas por e-mail por minuto; ceiling = teto emergencial global por minuto. */
    private void build(int perEmail, int ceiling) {
        build(perEmail, ceiling, 2000);
    }

    private void build(int perEmail, int ceiling, int maxTrackedEmails) {
        login = new LoginRateLimitFilter(
                new FixedWindowRateLimiter(perEmail, Duration.ofMinutes(1), maxTrackedEmails,
                        perEmail * FixedWindowRateLimiter.DEFAULT_OVERFLOW_MULTIPLIER, 200, clock),
                new RecentSuccessRegistry(clock, Duration.ofHours(24), 200), writer);
        rate = new RateLimitFilter(List.of(new RateLimitFilter.Rule("login", "POST", Pattern.compile("^/api/v1/auth/login$"),
                RateLimitFilter.GLOBAL_KEY, new FixedWindowRateLimiter(ceiling, Duration.ofMinutes(1), 1, clock))), writer);
        controllerCalls = 0;
    }

    private MockHttpServletResponse attempt(String email, String password) throws Exception {
        byte[] body = ("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}").getBytes(StandardCharsets.UTF_8);
        ProbeRequest request = new ProbeRequest("POST", LOGIN, new ByteArrayInputStream(body), body.length)
                .header("X-Forwarded-For", "6.6.6." + ThreadLocalRandom.current().nextInt(200));
        MockHttpServletResponse response = new MockHttpServletResponse();
        login.doFilter(request, response, (req, res) -> rate.doFilter(req, res, controller));
        return response;
    }

    private int status(String email, String password) throws Exception {
        return attempt(email, password).getStatus();
    }

    @Test
    void limitePorEmailRetornaTooManyRequestsComRetryAfterEFormatoApiError() throws Exception {
        build(3, 100);
        for (int i = 0; i < 3; i++) {
            assertThat(status("staff@x.com", "errada")).isEqualTo(401);
        }

        MockHttpServletResponse rejected = attempt("staff@x.com", "errada");

        assertThat(rejected.getStatus()).isEqualTo(429);
        assertThat(rejected.getHeader("Retry-After")).isEqualTo("60");
        assertThat(rejected.getContentAsString()).contains("\"status\":429").contains("Too Many Requests");
        assertThat(controllerCalls).as("a rejeitada não chegou ao controller").isEqualTo(3);
    }

    @Test
    void umEmailSobAtaqueNaoConsomeACotaDosDemais() throws Exception {
        build(3, 100);
        for (int i = 0; i < 10; i++) {
            attempt("staff@x.com", "errada");
        }

        assertThat(status("kitchen@x.com", "ok")).isEqualTo(200);
    }

    @Test
    void oEmailEUmaChaveDeAgrupamentoNormalizadaNaoUmaIdentidadeConfiavel() throws Exception {
        build(3, 100);
        for (int i = 0; i < 3; i++) {
            attempt("staff@x.com", "errada");
        }

        assertThat(status(" STAFF@X.com ", "errada")).as("mesma conta com caixa e espaços diferentes").isEqualTo(429);
    }

    @Test
    void voltaAAceitarDepoisDaJanela() throws Exception {
        build(1, 100);
        attempt("staff@x.com", "errada");
        assertThat(status("staff@x.com", "ok")).isEqualTo(429);

        clock.advance(Duration.ofMinutes(1));

        assertThat(status("staff@x.com", "ok")).isEqualTo(200);
    }

    @Test
    void varreduraDe500EmailsDistintosEContidaPeloTetoGlobalEAEquipeConhecidaContinuaLogando() throws Exception {
        build(10, 30);
        clock.advance(Duration.ofHours(1));
        assertThat(status("owner@x.com", "ok")).isEqualTo(200);   // 1º login: ainda consome o teto global
        assertThat(status("kitchen@x.com", "ok")).isEqualTo(200);

        int reachedPasswordCheck = 0;
        int limited = 0;
        for (int i = 0; i < 500; i++) {
            if (status("spray" + i + "@evil.example", "errada") == 429) {
                limited++;
            } else {
                reachedPasswordCheck++;
            }
        }

        assertThat(reachedPasswordCheck).as("teto 30 menos os 2 logins da equipe, ainda fora da faixa").isEqualTo(28);
        assertThat(limited).isEqualTo(472);
        assertThat(status("owner@x.com", "ok")).as("conta conhecida durante o ataque").isEqualTo(200);
        assertThat(status("kitchen@x.com", "ok")).as("conta conhecida durante o ataque").isEqualTo(200);
    }

    /**
     * Varredura com mais e-mails distintos do que o mapa por e-mail comporta: as chaves novas caem no balde de
     * overflow compartilhado. Uma conta conhecida cuja janela expirou não pode depender desse balde, senão a
     * varredura derruba o login de quem já entrou hoje.
     */
    @Test
    void varreduraMaiorQueOMapaPorEmailNaoBloqueiaContaConhecida() throws Exception {
        build(10, 100_000, 50);
        assertThat(status("owner@x.com", "ok")).isEqualTo(200);
        assertThat(status("kitchen@x.com", "ok")).isEqualTo(200);

        clock.advance(Duration.ofMinutes(1));
        for (int i = 0; i < 200; i++) {
            attempt("spray" + i + "@evil.example", "errada");   // 50 chaves no mapa + overflow (100) esgotado
        }
        assertThat(status("desconhecido@x.com", "ok")).as("conta desconhecida usa o overflow esgotado").isEqualTo(429);

        assertThat(status("owner@x.com", "ok")).as("conta conhecida durante a varredura").isEqualTo(200);
        assertThat(status("kitchen@x.com", "ok")).as("conta conhecida durante a varredura").isEqualTo(200);
    }

    @Test
    void limitacaoDocumentadaContaAindaDesconhecidaRecebe429DuranteUmAtaqueEmCurso() throws Exception {
        build(10, 5);
        for (int i = 0; i < 20; i++) {
            attempt("spray" + i + "@evil.example", "errada");
        }

        assertThat(status("primeiro-login-do-dia@x.com", "ok")).isEqualTo(429);

        clock.advance(Duration.ofMinutes(1));
        assertThat(status("primeiro-login-do-dia@x.com", "ok")).as("recupera na janela seguinte").isEqualTo(200);
    }

    @Test
    void quemSePassaPorContaConhecidaFicaLimitadoPorContaEOAtaqueNaoEIlimitado() throws Exception {
        build(10, 30);
        status("owner@x.com", "ok");
        controllerCalls = 0;

        int reached = 0;
        for (int i = 0; i < 100; i++) {
            if (status("owner@x.com", "chute" + i) != 429) {
                reached++;
            }
        }

        assertThat(reached).as("no máximo o limite por conta, não 100").isLessThanOrEqualTo(10);
        assertThat(controllerCalls).isEqualTo(reached);
        assertThat(status("owner@x.com", "ok")).as("limitação documentada: o dono também é atrasado na janela").isEqualTo(429);

        clock.advance(Duration.ofMinutes(1));
        assertThat(status("owner@x.com", "ok")).isEqualTo(200);
    }

    @Test
    void somenteUmaAutenticacaoBemSucedidaColocaOEmailNaFaixaReservada() throws Exception {
        build(10, 2);
        assertThat(status("a@x.com", "errada")).isEqualTo(401);
        assertThat(status("b@x.com", "errada")).isEqualTo(401);
        assertThat(status("c@x.com", "ok")).as("nunca autenticou: teto esgotado").isEqualTo(429);

        clock.advance(Duration.ofMinutes(1));
        assertThat(status("c@x.com", "ok")).isEqualTo(200);
        status("d@x.com", "errada");
        status("e@x.com", "errada");

        assertThat(status("c@x.com", "ok")).as("autenticou: passa com o teto esgotado").isEqualTo(200);
        assertThat(status("a@x.com", "ok")).as("só errou antes: continua sem faixa").isEqualTo(429);
    }

    @Test
    void aFaixaReservadaExpiraComOTtl() throws Exception {
        build(10, 1);
        status("t@x.com", "ok");
        status("u@x.com", "errada");
        assertThat(status("t@x.com", "ok")).isEqualTo(200);

        clock.advance(Duration.ofHours(24).plusMillis(1));
        status("v@x.com", "errada");

        assertThat(status("t@x.com", "ok")).as("TTL vencido: volta a disputar o teto").isEqualTo(429);
    }

    @Test
    void contentLengthAcimaDoLimiteRetorna413SemLerNenhumByteECorpoNaoEAlcancaOControlador() throws Exception {
        build(10, 100);
        ProbeRequest request = new ProbeRequest("POST", LOGIN, RepeatingStream.ofSize(1_048_576), 1_048_576);
        MockHttpServletResponse response = new MockHttpServletResponse();

        login.doFilter(request, response, controller);

        assertThat(response.getStatus()).isEqualTo(413);
        assertThat(response.getHeader("Connection")).isEqualTo("close");
        assertThat(request.streamWasOpened()).isFalse();
        assertThat(request.bytesServed()).isZero();
        assertThat(controllerCalls).isZero();
    }

    @Test
    void semContentLengthOFluxoInfinitoELidoNoMaximoLimiteMaisUmByteEViraResposta413() throws Exception {
        build(10, 100);
        ProbeRequest request = new ProbeRequest("POST", LOGIN, RepeatingStream.infinite(), -1);
        MockHttpServletResponse response = new MockHttpServletResponse();

        login.doFilter(request, response, controller);

        assertThat(response.getStatus()).isEqualTo(413);
        assertThat(request.bytesServed()).isLessThanOrEqualTo(RequestBodyLimitFilter.AUTH_BODY_LIMIT_BYTES + 1L);
        assertThat(controllerCalls).isZero();
    }

    @Test
    void corpoDeExatamenteOLimiteSemContentLengthPassa() throws Exception {
        build(10, 100);
        byte[] body = new byte[RequestBodyLimitFilter.AUTH_BODY_LIMIT_BYTES];
        Arrays.fill(body, (byte) ' ');
        byte[] json = "{\"email\":\"s@x.com\",\"password\":\"ok\"}".getBytes(StandardCharsets.UTF_8);
        System.arraycopy(json, 0, body, 0, json.length);
        ProbeRequest request = new ProbeRequest("POST", LOGIN, new ByteArrayInputStream(body), -1);
        MockHttpServletResponse response = new MockHttpServletResponse();

        login.doFilter(request, response, (req, res) -> rate.doFilter(req, res, controller));

        assertThat(controllerCalls).isEqualTo(1);
        assertThat(lastBody).isEqualTo(body);
    }

    @Test
    void osBytesEntreguesAoControladorSaoIdenticosAosRecebidos() throws Exception {
        build(10, 100);
        byte[] original = "{\"email\":\"é@x.com\",\"password\":\"ok\"}".getBytes(StandardCharsets.UTF_8);

        login.doFilter(new ProbeRequest("POST", LOGIN, new ByteArrayInputStream(original), original.length),
                new MockHttpServletResponse(), controller);

        assertThat(lastBody).isEqualTo(original);
    }

    @Test
    void emailExtraidoSoQuandoUtilizavel() {
        assertThat(LoginRateLimitFilter.declaredEmail("{\"email\":\"  Staff@X.COM \"}".getBytes(StandardCharsets.UTF_8)))
                .isEqualTo("staff@x.com");
        for (String unusable : new String[]{"{}", "[]", "nao e json", "", "{\"email\":123}", "{\"email\":\"  \"}",
                "{\"email\":\"" + "x".repeat(255) + "\"}"}) {
            assertThat(LoginRateLimitFilter.declaredEmail(unusable.getBytes(StandardCharsets.UTF_8)))
                    .as("corpo: %s", unusable.length() > 20 ? unusable.substring(0, 20) + "..." : unusable).isNull();
        }
        assertThat(LoginRateLimitFilter.declaredEmail(("{\"email\":\"" + "x".repeat(254) + "\"}").getBytes(StandardCharsets.UTF_8)))
                .hasSize(254);
    }

    @Test
    void corposSemEmailUtilizavelAindaChegamAoControladorMasCompartilhamUmBaldeProprio() throws Exception {
        build(2, 100);
        int reached = 0;
        for (String body : new String[]{"{}", "[]", "nao e json", "{\"email\":123}"}) {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            MockHttpServletResponse response = new MockHttpServletResponse();
            login.doFilter(new ProbeRequest("POST", LOGIN, new ByteArrayInputStream(bytes), bytes.length), response,
                    (req, res) -> rate.doFilter(req, res, controller));
            if (response.getStatus() != 429) {
                reached++;
            }
        }

        assertThat(reached).as("limite por conta (2) vale também para o balde '(sem-email)'").isEqualTo(2);
    }

    @Test
    void cabecalhosDeIpForjadosNaoMudamOResultado() throws Exception {
        build(2, 100);
        status("staff@x.com", "errada");
        status("staff@x.com", "errada");

        for (int i = 0; i < 20; i++) {
            byte[] body = "{\"email\":\"staff@x.com\",\"password\":\"errada\"}".getBytes(StandardCharsets.UTF_8);
            ProbeRequest request = new ProbeRequest("POST", LOGIN, new ByteArrayInputStream(body), body.length)
                    .header("X-Forwarded-For", "10.0.0." + i).header("X-Real-IP", "9.9.9." + i);
            MockHttpServletResponse response = new MockHttpServletResponse();
            login.doFilter(request, response, (req, res) -> rate.doFilter(req, res, controller));

            assertThat(response.getStatus()).isEqualTo(429);
        }
    }

    @Test
    void respostaDe429TemCorsSomenteParaOrigemPermitida() throws Exception {
        build(1, 100);
        status("staff@x.com", "errada");

        byte[] body = "{\"email\":\"staff@x.com\",\"password\":\"errada\"}".getBytes(StandardCharsets.UTF_8);
        MockHttpServletResponse allowed = new MockHttpServletResponse();
        login.doFilter(new ProbeRequest("POST", LOGIN, new ByteArrayInputStream(body), body.length).header("Origin", ORIGIN),
                allowed, controller);
        MockHttpServletResponse foreign = new MockHttpServletResponse();
        login.doFilter(new ProbeRequest("POST", LOGIN, new ByteArrayInputStream(body), body.length).header("Origin", "https://evil.example"),
                foreign, controller);

        assertThat(allowed.getStatus()).isEqualTo(429);
        assertThat(allowed.getHeader("Access-Control-Allow-Origin")).isEqualTo(ORIGIN);
        assertThat(allowed.getHeader("Access-Control-Expose-Headers")).isEqualTo("Retry-After");
        assertThat(foreign.getHeader("Access-Control-Allow-Origin")).isNull();
    }

    @Test
    void outrasRotasEMetodosNaoSaoAfetados() throws Exception {
        build(1, 1);
        int[] reached = {0};
        for (String[] request : new String[][]{{"GET", LOGIN}, {"OPTIONS", LOGIN}, {"POST", "/api/v1/auth/register"},
                {"POST", "/api/v1/orders"}}) {
            login.doFilter(new ProbeRequest(request[0], request[1], RepeatingStream.ofSize(5_000_000), 5_000_000),
                    new MockHttpServletResponse(), (req, res) -> reached[0]++);
        }

        assertThat(reached[0]).isEqualTo(4);
    }
}
