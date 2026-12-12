package com.pedacinhodemaria.config;

import jakarta.servlet.http.HttpServletRequest;

/** Caminho da requisição relativo ao contexto da aplicação, como usado pelas regras dos filtros HTTP. */
final class RequestPaths {

    private RequestPaths() {
    }

    static String of(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isEmpty() && uri.startsWith(contextPath)) {
            return uri.substring(contextPath.length());
        }
        return uri;
    }
}
