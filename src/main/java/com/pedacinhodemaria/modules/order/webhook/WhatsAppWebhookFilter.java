package com.pedacinhodemaria.modules.order.webhook;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/**
 * Autentica os POSTs do webhook da Meta ANTES de qualquer outra coisa chegar ao controller: confere a assinatura
 * HMAC sobre os bytes originais (ver WhatsAppWebhookGuard), recusa o que não for autêntico e entrega o corpo já lido
 * ao restante da cadeia. É a defesa que sustenta a rota pública sem JWT: sem assinatura válida nada é processado.
 * O GET de verificação passa direto (ele tem token próprio, tratado no controller).
 * Nunca registra o corpo, a assinatura nem os segredos.
 */
public class WhatsAppWebhookFilter extends OncePerRequestFilter {

    /** Marca na requisição que a assinatura foi validada; o controller exige esta marca (defesa em profundidade). */
    public static final String VERIFIED_ATTRIBUTE = WhatsAppWebhookFilter.class.getName() + ".VERIFIED";

    static final String SIGNATURE_HEADER = "X-Hub-Signature-256";

    private final WhatsAppWebhookSettings settings;

    public WhatsAppWebhookFilter(WhatsAppWebhookSettings settings) {
        this.settings = settings;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            chain.doFilter(request, response);
            return;
        }
        WhatsAppWebhookGuard.Result result = WhatsAppWebhookGuard.inspect(settings, request.getHeader(SIGNATURE_HEADER),
                request.getContentLengthLong(), request.getInputStream());
        switch (result.decision()) {
            case PROCEED -> {
                request.setAttribute(VERIFIED_ATTRIBUTE, Boolean.TRUE);
                chain.doFilter(new CachedBodyRequest(request, result.body()), response);
            }
            case NOT_CONFIGURED -> reject(response, HttpServletResponse.SC_SERVICE_UNAVAILABLE, "Webhook não configurado");
            case TOO_LARGE -> reject(response, HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE, "Corpo acima do limite");
            case SIGNATURE_INVALID -> reject(response, HttpServletResponse.SC_FORBIDDEN, "Assinatura inválida");
        }
    }

    private static void reject(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write("{\"status\":" + status + ",\"message\":\"" + message + "\"}");
    }

    /** Entrega ao restante da cadeia os mesmos bytes que foram autenticados. */
    static final class CachedBodyRequest extends HttpServletRequestWrapper {

        private final byte[] body;

        CachedBodyRequest(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = body;
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream source = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override
                public boolean isFinished() {
                    return source.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(ReadListener listener) {
                    throw new UnsupportedOperationException("leitura assíncrona não suportada");
                }

                @Override
                public int read() {
                    return source.read();
                }

                @Override
                public int read(byte[] target, int offset, int length) {
                    return source.read(target, offset, length);
                }
            };
        }

        @Override
        public BufferedReader getReader() {
            String encoding = getCharacterEncoding();
            Charset charset = encoding == null ? StandardCharsets.UTF_8 : Charset.forName(encoding);
            return new BufferedReader(new InputStreamReader(new ByteArrayInputStream(body), charset));
        }

        @Override
        public int getContentLength() {
            return body.length;
        }

        @Override
        public long getContentLengthLong() {
            return body.length;
        }
    }
}
