package com.pedacinhodemaria.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.lang.NonNull;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Guarda do POST /api/v1/auth/login. Cada tentativa custa um BCrypt (o TimingPasswordEncoder o
 * executa até para e-mail inexistente), mas não existe identidade confiável de cliente: atrás do
 * proxy do Render getRemoteAddr() é o IP do proxy e X-Forwarded-For pode ser forjado.
 *
 * Política, em camadas (todas em memória, sem bloqueio permanente de conta):
 *
 * 1. Por identidade DECLARADA (e-mail do corpo, em minúsculas): perEmailLimiter. Isola o dano: quem
 *    martela uma conta não consome a cota das demais. Não é segurança contra força bruta distribuída
 *    e não confia no e-mail como prova de nada: o e-mail é só uma chave de agrupamento.
 * 2. Teto emergencial GLOBAL (regra "login" do RateLimitFilter, app.http.rate-limit.login-per-minute):
 *    protege a CPU contra varredura de muitos e-mails diferentes.
 * 3. Faixa reservada: e-mails que autenticaram COM SUCESSO nas últimas horas (RecentSuccessRegistry)
 *    dispensam o teto global (atributo RateLimitFilter.ALREADY_ADMITTED_ATTRIBUTE), mas continuam
 *    sujeitos à camada 1, com vagas reservadas no limitador por e-mail (uma por conta conhecida): a
 *    varredura não consegue empurrá-las para o balde de overflow. Um atacante que varre e-mails aleatórios não derruba o login de quem já
 *    entrou hoje; e quem se passa por um e-mail conhecido fica limitado a perEmailPerMinute por conta.
 *
 * Limitações que NÃO somem sem identidade confiável ou proteção de borda:
 * - Quem ainda não autenticou (primeiro login do dia, ou depois de um reinício) compartilha o teto
 *   global com o atacante: com tráfego abusivo contínuo, o login dessa pessoa recebe 429.
 * - Quem conhece o e-mail de um funcionário consegue manter essa conta acima de perEmailPerMinute e,
 *   com isso, atrasar o login dela enquanto durar o ataque (a janela é de 1 minuto, nada é permanente).
 *
 * O corpo (no máximo AUTH_BODY_LIMIT_BYTES) é lido uma vez, em memória, para extrair o e-mail e
 * repassado byte a byte ao controller. Não lê nada de requisição declarada acima do limite.
 */
@Slf4j
public class LoginRateLimitFilter extends OncePerRequestFilter {

    public static final String LOGIN_PATH = "/api/v1/auth/login";

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int MAX_EMAIL_LENGTH = 254;
    private static final String UNKNOWN_IDENTITY_KEY = "(sem-email)";

    private final FixedWindowRateLimiter perEmailLimiter;
    private final RecentSuccessRegistry knownAccounts;
    private final HttpErrorResponseWriter errorWriter;
    private final AtomicLong rejections = new AtomicLong();

    public LoginRateLimitFilter(FixedWindowRateLimiter perEmailLimiter, RecentSuccessRegistry knownAccounts,
                                HttpErrorResponseWriter errorWriter) {
        this.perEmailLimiter = perEmailLimiter;
        this.knownAccounts = knownAccounts;
        this.errorWriter = errorWriter;
    }

    @Override
    protected boolean shouldNotFilter(@NonNull HttpServletRequest request) {
        return !"POST".equalsIgnoreCase(request.getMethod()) || !LOGIN_PATH.equals(RequestPaths.of(request));
    }

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain filterChain) throws ServletException, IOException {
        int bodyLimit = RequestBodyLimitFilter.AUTH_BODY_LIMIT_BYTES;
        if (request.getContentLengthLong() > bodyLimit) {
            rejectTooLarge(request, response, "declared_length_exceeds_limit");
            return;
        }

        CachedBodyHttpServletRequest cachedRequest;
        try {
            cachedRequest = new CachedBodyHttpServletRequest(request, bodyLimit);
        } catch (CachedBodyHttpServletRequest.BodyTooLargeException ex) {
            rejectTooLarge(request, response, "body_exceeds_limit");
            return;
        }

        String email = declaredEmail(cachedRequest.getCachedBody());
        // Conta conhecida usa as vagas reservadas do limitador: uma varredura de e-mails aleatórios que enche o mapa
        // e esgota o balde de overflow não leva a conta conhecida para esse balde (o que devolveria 429 a ela).
        boolean known = email != null && knownAccounts.contains(email);
        FixedWindowRateLimiter.Decision decision =
                perEmailLimiter.tryAcquire(email != null ? email : UNKNOWN_IDENTITY_KEY, known);
        if (!decision.allowed()) {
            rejectTooManyRequests(request, response, decision);
            return;
        }

        if (known) {
            cachedRequest.setAttribute(RateLimitFilter.ALREADY_ADMITTED_ATTRIBUTE, Boolean.TRUE);
        }

        filterChain.doFilter(cachedRequest, response);

        // Só uma autenticação bem-sucedida (200) coloca o e-mail na faixa reservada.
        if (email != null && response.getStatus() == HttpServletResponse.SC_OK) {
            knownAccounts.record(email);
        }
    }

    /** E-mail declarado no JSON, normalizado; null se ausente, inválido ou longo demais. Nunca lança. */
    static String declaredEmail(byte[] body) {
        try {
            JsonNode root = MAPPER.readTree(body);
            JsonNode email = root == null ? null : root.get("email");
            if (email == null || !email.isTextual()) {
                return null;
            }
            String normalized = email.asText().trim().toLowerCase(Locale.ROOT);
            return normalized.isEmpty() || normalized.length() > MAX_EMAIL_LENGTH ? null : normalized;
        } catch (IOException ex) {
            return null;
        }
    }

    private void rejectTooManyRequests(HttpServletRequest request, HttpServletResponse response,
                                       FixedWindowRateLimiter.Decision decision) throws IOException {
        sampledWarn("RATE_LIMITED rule=login-email retryAfterSeconds={} totalRejected={}", decision.retryAfterSeconds());
        response.setHeader("Retry-After", String.valueOf(decision.retryAfterSeconds()));
        errorWriter.write(request, response, HttpStatus.TOO_MANY_REQUESTS,
                "Muitas requisições. Tente novamente em instantes.");
    }

    private void rejectTooLarge(HttpServletRequest request, HttpServletResponse response, String reason)
            throws IOException {
        long count = rejections.incrementAndGet();
        if (count == 1 || count % 100 == 0) {
            log.warn("REQUEST_BODY_REJECTED path={} reason={} totalRejected={}", LOGIN_PATH, reason, count);
        }
        response.setHeader("Connection", "close");
        errorWriter.write(request, response, HttpStatus.PAYLOAD_TOO_LARGE,
                "Corpo da requisição excede o limite permitido");
    }

    /** Registra a primeira rejeição e depois uma a cada 100: evita amplificação de log por flood. Nunca loga o e-mail. */
    private void sampledWarn(String format, long retryAfterSeconds) {
        long count = rejections.incrementAndGet();
        if (count == 1 || count % 100 == 0) {
            log.warn(format, retryAfterSeconds, count);
        }
    }
}
