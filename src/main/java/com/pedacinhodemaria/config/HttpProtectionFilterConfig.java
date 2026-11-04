package com.pedacinhodemaria.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Registra os filtros de proteção HTTP de /api/*, ambos ANTES do Spring Security (e depois do
 * WarmupGateFilter e do HmacAuthenticationFilter, que mantêm suas posições):
 * HIGHEST_PRECEDENCE (warm-up) → +1 (HMAC, só /internal/payments/*) → +2 (limite de taxa) → +3 (limite de corpo).
 *
 * Todas as chaves de configuração são opcionais, têm valor padrão e são validadas na criação do
 * bean: valor fora da faixa derruba a inicialização em vez de desativar a proteção em silêncio.
 *
 * Regras de limite de taxa e a justificativa de cada uma (evidência no código):
 *
 *  - POST /api/v1/orders/{orderCode}/payment, chave = orderCode, 6/min: CreatePaymentUseCase chama
 *    reconcile (consulta ao Mercado Pago) sempre que já existe tentativa ativa. Sem limite, repetir
 *    a chamada amplifica consultas ao provedor. Uso legítimo: uma ou poucas chamadas por pedido.
 *  - GET  /api/v1/orders/{orderCode}/payment, chave = orderCode, 60/min: GetPaymentUseCase também
 *    reconcilia a cada consulta enquanto o pagamento está ativo. Folga ampla para o polling do app.
 *  - POST /api/v1/auth/login, balde global, 30/min: cada tentativa custa um BCrypt (o
 *    TimingPasswordEncoder o executa mesmo para e-mail inexistente), então uma enxurrada satura a CPU
 *    e derruba pedidos e webhooks. Trade-off assumido: durante um ataque o login da equipe fica
 *    indisponível, mas o atendimento continua. Uso legítimo: poucos logins por dia.
 *  - POST /api/v1/auth/register, balde global, 10/min: cadastro é público e também roda BCrypt e grava no banco.
 *
 * Decisões de NÃO limitar: criação de pedidos (POST /api/v1/orders) e consulta de pedido. Sem
 * identidade confiável do cliente só seria possível um teto global, que transformaria um flood em
 * indisponibilidade para clientes reais sem impedir a poluição; o custo por requisição já é limitado
 * pelo limite de corpo e pelos tetos de DTO. Rever quando houver IP de origem confiável (ver relatório S38).
 *
 * Limitações: contadores por instância e zerados a cada reinício; com mais de uma instância o limite
 * efetivo multiplica. Chaves de orderCode são controladas pelo cliente; o teto de chaves rastreadas
 * mantém a memória limitada, ao custo de um flood de chaves poder zerar contadores (ver FixedWindowRateLimiter).
 */
@Configuration
public class HttpProtectionFilterConfig {

    static final int MAX_PER_MINUTE_ALLOWED = 10_000;
    static final int MAX_TRACKED_KEYS_ALLOWED = 100_000;

    @Bean
    public FilterRegistrationBean<RateLimitFilter> rateLimitFilterRegistration(
            Clock clock,
            @Value("${app.cors.allowed-origins}") List<String> allowedOrigins,
            @Value("${app.http.rate-limit.enabled:true}") boolean enabled,
            @Value("${app.http.rate-limit.login-per-minute:30}") int loginPerMinute,
            @Value("${app.http.rate-limit.register-per-minute:10}") int registerPerMinute,
            @Value("${app.http.rate-limit.payment-create-per-minute:6}") int paymentCreatePerMinute,
            @Value("${app.http.rate-limit.payment-status-per-minute:60}") int paymentStatusPerMinute,
            @Value("${app.http.rate-limit.max-tracked-keys:10000}") int maxTrackedKeys) {

        List<RateLimitFilter.Rule> rules = rateLimitRules(clock, loginPerMinute, registerPerMinute,
                paymentCreatePerMinute, paymentStatusPerMinute, maxTrackedKeys);

        FilterRegistrationBean<RateLimitFilter> registration = new FilterRegistrationBean<>();
        registration.setFilter(new RateLimitFilter(rules, new HttpErrorResponseWriter(allowedOrigins)));
        registration.addUrlPatterns("/api/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 2);
        registration.setEnabled(enabled);
        return registration;
    }

    @Bean
    public FilterRegistrationBean<RequestBodyLimitFilter> requestBodyLimitFilterRegistration(
            @Value("${app.cors.allowed-origins}") List<String> allowedOrigins,
            @Value("${app.http.body-limit.enabled:true}") boolean enabled) {

        FilterRegistrationBean<RequestBodyLimitFilter> registration = new FilterRegistrationBean<>();
        registration.setFilter(new RequestBodyLimitFilter(RequestBodyLimitFilter.defaultRules(),
                RequestBodyLimitFilter.DEFAULT_API_LIMIT_BYTES, new HttpErrorResponseWriter(allowedOrigins)));
        registration.addUrlPatterns("/api/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 3);
        registration.setEnabled(enabled);
        return registration;
    }

    static List<RateLimitFilter.Rule> rateLimitRules(Clock clock, int loginPerMinute, int registerPerMinute,
                                                     int paymentCreatePerMinute, int paymentStatusPerMinute,
                                                     int maxTrackedKeys) {
        requireInRange("login-per-minute", loginPerMinute, MAX_PER_MINUTE_ALLOWED);
        requireInRange("register-per-minute", registerPerMinute, MAX_PER_MINUTE_ALLOWED);
        requireInRange("payment-create-per-minute", paymentCreatePerMinute, MAX_PER_MINUTE_ALLOWED);
        requireInRange("payment-status-per-minute", paymentStatusPerMinute, MAX_PER_MINUTE_ALLOWED);
        requireInRange("max-tracked-keys", maxTrackedKeys, MAX_TRACKED_KEYS_ALLOWED);

        Duration minute = Duration.ofMinutes(1);
        Pattern payment = Pattern.compile("^/api/v1/orders/([^/]+)/payment$");
        return List.of(
                new RateLimitFilter.Rule("payment-create", "POST", payment, RateLimitFilter.ORDER_CODE_KEY,
                        new FixedWindowRateLimiter(paymentCreatePerMinute, minute, maxTrackedKeys, clock)),
                new RateLimitFilter.Rule("payment-status", "GET", payment, RateLimitFilter.ORDER_CODE_KEY,
                        new FixedWindowRateLimiter(paymentStatusPerMinute, minute, maxTrackedKeys, clock)),
                new RateLimitFilter.Rule("login", "POST", Pattern.compile("^/api/v1/auth/login$"),
                        RateLimitFilter.GLOBAL_KEY, new FixedWindowRateLimiter(loginPerMinute, minute, 1, clock)),
                new RateLimitFilter.Rule("register", "POST", Pattern.compile("^/api/v1/auth/register$"),
                        RateLimitFilter.GLOBAL_KEY, new FixedWindowRateLimiter(registerPerMinute, minute, 1, clock)));
    }

    private static void requireInRange(String name, int value, int max) {
        if (value < 1 || value > max) {
            throw new IllegalArgumentException(
                    "app.http.rate-limit." + name + " deve estar entre 1 e " + max + " (recebido: " + value + ")");
        }
    }
}
