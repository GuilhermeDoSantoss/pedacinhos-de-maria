package com.pedacinhodemaria.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.pedacinhodemaria.shared.dto.ApiError;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;

import java.io.IOException;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;

/**
 * Escreve respostas de erro no formato ApiError para filtros que rejeitam a requisição ANTES do
 * Spring MVC (413 e 429), onde o GlobalExceptionHandler não participa.
 *
 * Esses filtros rodam antes da cadeia do Spring Security — e, portanto, antes do CorsFilter dela.
 * Sem cabeçalho CORS, o navegador esconderia o status do front-end ("erro de rede"). Por isso a
 * origem é ecoada SOMENTE se estiver na mesma lista de origens permitidas do SecurityConfig
 * (app.cors.allowed-origins); origem fora da lista não recebe cabeçalho algum.
 */
public class HttpErrorResponseWriter {

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    private final Set<String> allowedOrigins = new HashSet<>();

    public HttpErrorResponseWriter(Collection<String> allowedOrigins) {
        if (allowedOrigins != null) {
            for (String origin : allowedOrigins) {
                if (origin != null && !origin.isBlank()) {
                    this.allowedOrigins.add(origin.trim());
                }
            }
        }
    }

    public void write(HttpServletRequest request, HttpServletResponse response, HttpStatus status, String message)
            throws IOException {
        response.setStatus(status.value());
        applyCors(request, response);
        // Charset definido ANTES de getWriter(): a mensagem tem acentos.
        response.setCharacterEncoding("UTF-8");
        response.setContentType("application/json");
        ApiError body = ApiError.of(status.value(), status.getReasonPhrase(), message, request.getRequestURI());
        response.getWriter().write(MAPPER.writeValueAsString(body));
    }

    private void applyCors(HttpServletRequest request, HttpServletResponse response) {
        String origin = request.getHeader("Origin");
        if (origin == null) {
            return;
        }
        if (allowedOrigins.contains("*")) {
            response.setHeader("Access-Control-Allow-Origin", "*");
        } else if (allowedOrigins.contains(origin)) {
            response.setHeader("Access-Control-Allow-Origin", origin);
            response.addHeader("Vary", "Origin");
        } else {
            return;
        }
        response.setHeader("Access-Control-Expose-Headers", "Retry-After");
    }
}
