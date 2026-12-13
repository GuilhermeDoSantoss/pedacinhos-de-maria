package com.pedacinhodemaria.config;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.util.UriUtils;

import java.nio.charset.StandardCharsets;

/**
 * Caminho da requisição relativo ao contexto da aplicação, como usado pelas regras dos filtros HTTP.
 *
 * O caminho é DECODIFICADO, porque é assim que o Spring MVC escolhe o controller: /auth/logi%6E chega ao mesmo
 * método de /auth/login. Um filtro que comparasse o texto bruto deixaria qualquer grafia codificada da rota
 * passar sem limite de taxa nem de corpo. Uma sequência de escape inválida mantém o texto bruto: não casa com
 * nenhuma regra e o container a recusa por conta própria.
 */
final class RequestPaths {

    private RequestPaths() {
    }

    static String of(HttpServletRequest request) {
        String uri = decode(request.getRequestURI());
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isEmpty() && uri.startsWith(contextPath)) {
            return uri.substring(contextPath.length());
        }
        return uri;
    }

    private static String decode(String rawUri) {
        if (rawUri == null) {
            return "";
        }
        if (rawUri.indexOf('%') < 0) {
            return rawUri;
        }
        try {
            return UriUtils.decode(rawUri, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ex) {
            return rawUri;
        }
    }
}
