package com.pedacinhodemaria.config;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/**
 * Registra HmacAuthenticationFilter escopado só a /internal/payments/**,
 * com precedência logo abaixo de WarmupGateFilter (HIGHEST_PRECEDENCE) —
 * ou seja, roda DEPOIS do gate de warmup (uma requisição durante o startup
 * ainda recebe 503 do WarmupGateFilter, nunca chega aqui) e ANTES da cadeia
 * do Spring Security (cujo filtro é registrado em uma ordem bem menos
 * precedente por padrão), garantindo que uma assinatura inválida nunca
 * alcance SecurityConfig nem o controller.
 *
 * O padrão de URL "/internal/payments/*" é mapeamento de path do próprio
 * Servlet (termina em "/*"), então cobre também
 * "/internal/payments/{id}/events" e qualquer sub-rota futura sob este
 * prefixo — mesmo mecanismo de escopo já usado por WarmupGateFilter
 * (registrado com "/*" para cobrir tudo; aqui restringimos ao prefixo
 * específico deste endpoint).
 */
@Configuration
@RequiredArgsConstructor
public class HmacFilterConfig {

    private final HmacSignatureVerifier hmacSignatureVerifier;

    /**
     * @param maxBodyBytes teto do corpo assinado. A chave é opcional: sem ela vale o padrão
     *                     de HmacAuthenticationFilter.DEFAULT_MAX_BODY_BYTES (64 KiB). Valor
     *                     não positivo ou acima de HmacAuthenticationFilter.MAX_ALLOWED_BODY_BYTES
     *                     faz a aplicação falhar na inicialização (fail-fast), nunca em silêncio.
     */
    @Bean
    public FilterRegistrationBean<HmacAuthenticationFilter> hmacAuthenticationFilterRegistration(
            @Value("${app.internal.payment-events-max-body-bytes:65536}") int maxBodyBytes) {
        FilterRegistrationBean<HmacAuthenticationFilter> registration = new FilterRegistrationBean<>();
        registration.setFilter(new HmacAuthenticationFilter(hmacSignatureVerifier, maxBodyBytes));
        registration.addUrlPatterns("/internal/payments/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 1);
        return registration;
    }
}