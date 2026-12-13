package com.pedacinhodemaria.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.lang.NonNull;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Controle de abuso em memória para um conjunto PEQUENO e explícito de rotas públicas. Resposta
 * 429 com Retry-After.
 *
 * Identidade do cliente: o filtro NÃO usa IP nem X-Forwarded-For. Atrás do proxy do Render, sem
 * server.forward-headers-strategy configurada, getRemoteAddr() é o IP do proxy (todos os clientes
 * pareceriam um só) e o cabeçalho de encaminhamento pode ser forjado por quem chama. As chaves são
 * o RECURSO protegido (orderCode) ou um teto global — nunca um valor que o cliente possa trocar
 * para fugir do limite. Ver HttpProtectionFilterConfig para as regras e as trocas assumidas.
 *
 * Não se aplica a /internal/** (Consumer Lambda, protegido por HMAC) nem a rotas fora de /api/.
 * OPTIONS (preflight) passa direto. A primeira regra que casa decide.
 */
@Slf4j
public class RateLimitFilter extends OncePerRequestFilter {

    /**
     * releaseKeyOnNotFound: depois de atender a requisição, se a resposta for 404 essa requisição é devolvida
     * ao limitador (e a chave deixa de ser rastreada quando não sobra nenhuma contada). Um código de pedido
     * inexistente (ou pedido ainda sem pagamento) não custa nada ao provedor e não deve ocupar vaga rastreada;
     * assim, encher o mapa exige códigos VÁLIDOS. Só a própria requisição é devolvida: uma grafia inexistente
     * do código (pm-... em vez de PM-...) cai na mesma chave e não pode apagar as tentativas do pedido real.
     */
    public record Rule(String name, String method, Pattern path, Function<Matcher, String> keyOf,
                       FixedWindowRateLimiter limiter, boolean releaseKeyOnNotFound) {

        public Rule(String name, String method, Pattern path, Function<Matcher, String> keyOf,
                    FixedWindowRateLimiter limiter) {
            this(name, method, path, keyOf, limiter, false);
        }
    }

    /**
     * Atributo de requisição (só o servidor consegue defini-lo) que marca a requisição como já
     * admitida por um guarda mais específico, dispensando as regras deste filtro. Usado pelo
     * LoginRateLimitFilter para a faixa reservada de contas que já autenticaram recentemente.
     */
    public static final String ALREADY_ADMITTED_ATTRIBUTE = RateLimitFilter.class.getName() + ".ALREADY_ADMITTED";

    /** Chave constante: um único balde para a rota inteira. */
    public static final Function<Matcher, String> GLOBAL_KEY = matcher -> "global";

    /** Chave pelo orderCode (grupo 1 do padrão), normalizado e truncado para não inflar a memória. */
    public static final Function<Matcher, String> ORDER_CODE_KEY =
            matcher -> truncate(matcher.group(1).toUpperCase(Locale.ROOT), 64);

    private final List<Rule> rules;
    private final HttpErrorResponseWriter errorWriter;
    private final ConcurrentHashMap<String, AtomicLong> rejectionsByRule = new ConcurrentHashMap<>();

    public RateLimitFilter(List<Rule> rules, HttpErrorResponseWriter errorWriter) {
        this.rules = List.copyOf(rules);
        this.errorWriter = errorWriter;
    }

    @Override
    protected boolean shouldNotFilter(@NonNull HttpServletRequest request) {
        return !RequestPaths.of(request).startsWith("/api/") || "OPTIONS".equalsIgnoreCase(request.getMethod());
    }

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain filterChain) throws ServletException, IOException {
        if (request.getAttribute(ALREADY_ADMITTED_ATTRIBUTE) != null) {
            filterChain.doFilter(request, response);
            return;
        }

        String path = RequestPaths.of(request);
        String method = request.getMethod();

        for (Rule rule : rules) {
            if (!rule.method().equalsIgnoreCase(method)) {
                continue;
            }
            Matcher matcher = rule.path().matcher(path);
            if (!matcher.matches()) {
                continue;
            }
            String key = rule.keyOf().apply(matcher);
            FixedWindowRateLimiter.Decision decision = rule.limiter().tryAcquire(key);
            if (!decision.allowed()) {
                reject(request, response, rule, decision);
                return;
            }
            if (rule.releaseKeyOnNotFound()) {
                filterChain.doFilter(request, response);
                if (response.getStatus() == HttpServletResponse.SC_NOT_FOUND) {
                    rule.limiter().refund(key);
                }
                return;
            }
            break;
        }
        filterChain.doFilter(request, response);
    }

    private void reject(HttpServletRequest request, HttpServletResponse response, Rule rule,
                        FixedWindowRateLimiter.Decision decision) throws IOException {
        // Primeira rejeição e depois uma a cada 100 por regra: evita amplificação de log por flood.
        long count = rejectionsByRule.computeIfAbsent(rule.name(), name -> new AtomicLong()).incrementAndGet();
        if (count == 1 || count % 100 == 0) {
            log.warn("RATE_LIMITED rule={} retryAfterSeconds={} totalRejected={}",
                    rule.name(), decision.retryAfterSeconds(), count);
        }
        response.setHeader("Retry-After", String.valueOf(decision.retryAfterSeconds()));
        errorWriter.write(request, response, HttpStatus.TOO_MANY_REQUESTS,
                "Muitas requisições. Tente novamente em instantes.");
    }

    private static String truncate(String value, int maxLength) {
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }
}
