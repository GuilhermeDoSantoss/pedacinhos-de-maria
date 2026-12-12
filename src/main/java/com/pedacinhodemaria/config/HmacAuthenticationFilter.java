package com.pedacinhodemaria.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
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
public class HmacAuthenticationFilter extends OncePerRequestFilter {

    private static final String SIGNATURE_HEADER = "X-Signature";
    private static final String TIMESTAMP_HEADER = "X-Timestamp";

    /**
     * Teto padrão do corpo assinado. Os eventos de pagamento normalizados têm
     * poucos campos (PaymentEventRequest); 64 KiB dá folga ampla ao campo
     * livre "payload" e continua muito abaixo do que valeria a pena alocar
     * para uma chamada ainda não autenticada.
     */
    public static final int DEFAULT_MAX_BODY_BYTES = 64 * 1024;

    /**
     * Teto máximo ACEITO PARA CONFIGURAÇÃO. Um valor acima disso é recusado na
     * construção (a aplicação não sobe) em vez de degradar a proteção em
     * silêncio: cada requisição ainda não autenticada pode ocupar até este
     * número de bytes em memória (e o Tomcat atende várias em paralelo), então
     * um teto configurável sem limite equivale a não ter teto. Elevar este
     * valor exige uma alteração de código revisada, não só de propriedade.
     */
    public static final int MAX_ALLOWED_BODY_BYTES = 256 * 1024;

    private final HmacSignatureVerifier signatureVerifier;
    private final int maxBodyBytes;

    public HmacAuthenticationFilter(HmacSignatureVerifier signatureVerifier) {
        this(signatureVerifier, DEFAULT_MAX_BODY_BYTES);
    }

    public HmacAuthenticationFilter(HmacSignatureVerifier signatureVerifier, int maxBodyBytes) {
        if (maxBodyBytes <= 0 || maxBodyBytes > MAX_ALLOWED_BODY_BYTES) {
            throw new IllegalArgumentException(
                    "maxBodyBytes deve estar entre 1 e " + MAX_ALLOWED_BODY_BYTES + " (recebido: " + maxBodyBytes + ")");
        }
        this.signatureVerifier = signatureVerifier;
        this.maxBodyBytes = maxBodyBytes;
    }

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                     @NonNull HttpServletResponse response,
                                     @NonNull FilterChain filterChain) throws ServletException, IOException {

        // Verificações baratas ANTES de tocar no corpo: uma chamada sem os
        // headers de assinatura é rejeitada sem alocar nada proporcional ao
        // que o cliente enviou.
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

        // Content-Length declarado acima do teto: recusa sem ler nenhum byte.
        if (request.getContentLengthLong() > maxBodyBytes) {
            rejectTooLarge(response, request.getRequestURI(), "declared_length_exceeds_limit");
            return;
        }

        // Leitura com teto: cobre também corpo sem Content-Length (chunked) ou
        // que ultrapasse o que foi declarado. Lê no máximo maxBodyBytes + 1 bytes.
        CachedBodyHttpServletRequest cachedRequest;
        try {
            cachedRequest = new CachedBodyHttpServletRequest(request, maxBodyBytes);
        } catch (CachedBodyHttpServletRequest.BodyTooLargeException ex) {
            rejectTooLarge(response, request.getRequestURI(), "body_exceeds_limit");
            return;
        }

        boolean valid = signatureVerifier.isValid(cachedRequest.getCachedBody(), timestamp, signatureHeader);
        if (!valid) {
            reject(response, request.getRequestURI(), "signature_mismatch_or_expired");
            return;
        }

        filterChain.doFilter(cachedRequest, response);
    }

    private void rejectTooLarge(HttpServletResponse response, String path, String reason) throws IOException {
        log.warn("INTERNAL_BODY_REJECTED path={} reason={} limitBytes={}", path, reason, maxBodyBytes);
        response.setStatus(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
        // Não reaproveita a conexão: o restante do corpo não foi consumido.
        response.setHeader("Connection", "close");
        // UTF-8 explícito: a mensagem tem acentos e o charset padrão do container para
        // getWriter() não é UTF-8. Definido ANTES de getWriter().
        response.setCharacterEncoding("UTF-8");
        response.setContentType("application/json");
        response.getWriter().write(
                "{\"status\":413,\"error\":\"Payload Too Large\",\"message\":\"Corpo da requisição excede o limite permitido\"}");
    }

    private void reject(HttpServletResponse response, String path, String reason) throws IOException {
        log.warn("INTERNAL_HMAC_REJECTED path={} reason={}", path, reason);
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json");
        response.getWriter().write(
                "{\"status\":401,\"error\":\"Unauthorized\",\"message\":\"Assinatura inválida ou ausente\"}");
    }
}