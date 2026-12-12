package com.pedacinhodemaria.config;

import com.pedacinhodemaria.shared.exception.RequestBodyTooLargeException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.lang.NonNull;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * Limite de tamanho do corpo das rotas /api/**, com ou sem Content-Length.
 *
 * - Content-Length declarado acima do limite: 413 imediato, sem ler nenhum byte.
 * - Sem Content-Length (chunked) ou com Content-Length mentiroso: o corpo NÃO é lido aqui. A
 *   requisição segue embrulhada num stream que conta os bytes à medida que o controller/Jackson
 *   os consome, lê no máximo limite + 1 bytes do container e lança RequestBodyTooLargeException
 *   ao ultrapassar; o GlobalExceptionHandler a traduz em 413. Streaming: nada é bufferizado e
 *   rotas protegidas nunca leem o corpo de quem não passou na autenticação.
 *
 * Não se aplica a /internal/** (o HmacAuthenticationFilter tem o próprio limite sobre os bytes
 * assinados), nem a /ws/**, /actuator/** ou qualquer rota fora de /api/. Requisições OPTIONS
 * (preflight CORS) passam direto. Os bytes do corpo nunca são alterados.
 *
 * Não depende de configuração de multipart/formulário do Tomcat, que não limita JSON.
 */
@Slf4j
public class RequestBodyLimitFilter extends OncePerRequestFilter {

    /** Limite para qualquer rota de /api/ sem regra específica (rota nova não fica sem teto). */
    public static final int DEFAULT_API_LIMIT_BYTES = 64 * 1024;

    /** Teto de login e cadastro (e-mail 254 + senha até 1024 caracteres, com folga). Compartilhado com LoginRateLimitFilter. */
    public static final int AUTH_BODY_LIMIT_BYTES = 8 * 1024;

    public record Rule(Pattern path, int maxBytes) {
    }

    /**
     * Tetos calculados a partir dos DTOs reais: login (e-mail 254 + senha 1024 caracteres),
     * cadastro, criação de pedido (até 2 listas de 20 ids de 64 caracteres) e troca de status da
     * cozinha. Cada um fica a várias vezes o maior corpo legítimo possível.
     */
    public static List<Rule> defaultRules() {
        return List.of(
                new Rule(Pattern.compile("^/api/v1/auth/(login|register)$"), AUTH_BODY_LIMIT_BYTES),
                new Rule(Pattern.compile("^/api/v1/orders$"), 16 * 1024),
                new Rule(Pattern.compile("^/api/v1/kitchen/orders/[^/]+/status$"), 4 * 1024));
    }

    private final List<Rule> rules;
    private final int defaultLimitBytes;
    private final HttpErrorResponseWriter errorWriter;
    private final AtomicLong rejections = new AtomicLong();

    public RequestBodyLimitFilter(List<Rule> rules, int defaultLimitBytes, HttpErrorResponseWriter errorWriter) {
        if (defaultLimitBytes <= 0) {
            throw new IllegalArgumentException("defaultLimitBytes deve ser positivo");
        }
        for (Rule rule : rules) {
            if (rule.maxBytes() <= 0) {
                throw new IllegalArgumentException("maxBytes de cada regra deve ser positivo");
            }
        }
        this.rules = List.copyOf(rules);
        this.defaultLimitBytes = defaultLimitBytes;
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
        int limit = limitFor(RequestPaths.of(request));

        if (request.getContentLengthLong() > limit) {
            reject(request, response, limit, "declared_length_exceeds_limit");
            return;
        }

        try {
            filterChain.doFilter(new LimitedRequest(request, limit), response);
        } catch (RequestBodyTooLargeException ex) {
            if (response.isCommitted()) {
                throw ex;
            }
            reject(request, response, limit, "body_exceeds_limit");
        }
    }

    int limitFor(String path) {
        for (Rule rule : rules) {
            if (rule.path().matcher(path).matches()) {
                return rule.maxBytes();
            }
        }
        return defaultLimitBytes;
    }

    private void reject(HttpServletRequest request, HttpServletResponse response, int limit, String reason)
            throws IOException {
        // Registra a primeira rejeição e depois uma a cada 100: evita amplificação de log por flood.
        long count = rejections.incrementAndGet();
        if (count == 1 || count % 100 == 0) {
            log.warn("REQUEST_BODY_REJECTED path={} reason={} limitBytes={} totalRejected={}",
                    request.getRequestURI(), reason, limit, count);
        }
        // O restante do corpo não foi consumido: não reaproveitar a conexão.
        response.setHeader("Connection", "close");
        errorWriter.write(request, response, HttpStatus.PAYLOAD_TOO_LARGE,
                "Corpo da requisição excede o limite permitido");
    }

    /** Requisição cujo corpo só pode ser lido até o limite. Não altera nem armazena os bytes. */
    private static final class LimitedRequest extends HttpServletRequestWrapper {

        private final int limit;
        private LimitedInputStream stream;
        private BufferedReader reader;

        LimitedRequest(HttpServletRequest request, int limit) {
            super(request);
            this.limit = limit;
        }

        @Override
        public ServletInputStream getInputStream() throws IOException {
            if (reader != null) {
                throw new IllegalStateException("getReader() já foi chamado nesta requisição");
            }
            if (stream == null) {
                stream = new LimitedInputStream(super.getInputStream(), limit);
            }
            return stream;
        }

        @Override
        public BufferedReader getReader() throws IOException {
            if (stream != null) {
                throw new IllegalStateException("getInputStream() já foi chamado nesta requisição");
            }
            if (reader == null) {
                reader = new BufferedReader(new InputStreamReader(
                        new LimitedInputStream(super.getInputStream(), limit), requestCharset()));
            }
            return reader;
        }

        private Charset requestCharset() {
            String encoding = getCharacterEncoding();
            if (encoding == null) {
                return StandardCharsets.UTF_8;
            }
            try {
                return Charset.forName(encoding);
            } catch (IllegalArgumentException ex) {
                return StandardCharsets.UTF_8;
            }
        }
    }

    private static final class LimitedInputStream extends ServletInputStream {

        private final ServletInputStream delegate;
        private final long limit;
        private long total;

        LimitedInputStream(ServletInputStream delegate, long limit) {
            this.delegate = delegate;
            this.limit = limit;
        }

        @Override
        public int read() throws IOException {
            int value = delegate.read();
            if (value >= 0) {
                count(1);
            }
            return value;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            if (length == 0) {
                return 0;
            }
            // Nunca pede ao container mais de (limite - já lido + 1) bytes: detecta o excesso
            // lendo no máximo um byte além do teto.
            int allowed = (int) Math.min(length, limit - total + 1L);
            int count = delegate.read(buffer, offset, allowed);
            if (count > 0) {
                count(count);
            }
            return count;
        }

        private void count(int bytes) throws RequestBodyTooLargeException {
            total += bytes;
            if (total > limit) {
                throw new RequestBodyTooLargeException(limit);
            }
        }

        @Override
        public int available() throws IOException {
            return delegate.available();
        }

        @Override
        public void close() throws IOException {
            delegate.close();
        }

        @Override
        public boolean isFinished() {
            return delegate.isFinished();
        }

        @Override
        public boolean isReady() {
            return delegate.isReady();
        }

        @Override
        public void setReadListener(ReadListener readListener) {
            // Leitura assíncrona contornaria a contagem; o MVC bloqueante usado aqui não a utiliza.
            throw new UnsupportedOperationException("Leitura assíncrona não suportada em rotas com limite de corpo");
        }
    }
}
