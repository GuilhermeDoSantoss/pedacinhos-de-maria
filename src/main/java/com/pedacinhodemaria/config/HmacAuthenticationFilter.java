package com.pedacinhodemaria.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.lang.NonNull;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Único guardião de autenticidade do endpoint /internal/payments/**. Não
 * usa Spring Security/JWT — não existe "usuário" numa chamada
 * máquina-a-máquina da Consumer Lambda; por isso este filtro roda ANTES da
 * cadeia do Spring Security (ver HmacFilterConfig) e, se a assinatura for
 * inválida, responde 401 diretamente sem nunca chamar
 * filterChain.doFilter adiante — a requisição nunca alcança
 * SecurityConfig nem o controller.
 *
 * SecurityConfig marca esta rota como permitAll() propositalmente: a
 * autorização real já aconteceu aqui, não faz sentido pedir para o Spring
 * Security reautenticar algo que não é uma sessão de usuário.
 *
 * Um 401 aqui NUNCA deveria acontecer em operação normal (o secret é
 * compartilhado e estável entre Consumer Lambda e Spring) — se acontecer,
 * é sinal de secret rotacionado incorretamente ou tentativa de forjar
 * requisição. Logado em WARN com detalhe suficiente para investigação,
 * sem nunca logar o valor da assinatura recebida nem do secret.
 */
@Slf4j
@RequiredArgsConstructor
public class HmacAuthenticationFilter extends OncePerRequestFilter {

    private static final String SIGNATURE_HEADER = "X-Signature";
    private static final String TIMESTAMP_HEADER = "X-Timestamp";

    private final HmacSignatureVerifier signatureVerifier;

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                     @NonNull HttpServletResponse response,
                                     @NonNull FilterChain filterChain) throws ServletException, IOException {

        CachedBodyHttpServletRequest cachedRequest = new CachedBodyHttpServletRequest(request);

        String signatureHeader = request.getHeader(SIGNATURE_HEADER);
        String timestampHeader = request.getHeader(TIMESTAMP_HEADER);

        if (signatureHeader == null || timestampHeader == null) {
            reject(response, request.getRequestURI(), "missing_header");
            return;
        }

        long timestamp;
        try {
            timestamp = Long.parseLong(timestampHeader);
        } catch (NumberFormatException ex) {
            reject(response, request.getRequestURI(), "invalid_timestamp_format");
            return;
        }

        boolean valid = signatureVerifier.isValid(cachedRequest.getCachedBody(), timestamp, signatureHeader);
        if (!valid) {
            reject(response, request.getRequestURI(), "signature_mismatch_or_expired");
            return;
        }

        filterChain.doFilter(cachedRequest, response);
    }

    private void reject(HttpServletResponse response, String path, String reason) throws IOException {
        log.warn("INTERNAL_HMAC_REJECTED path={} reason={}", path, reason);
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json");
        response.getWriter().write(
                "{\"status\":401,\"error\":\"Unauthorized\",\"message\":\"Assinatura inválida ou ausente\"}");
    }
}