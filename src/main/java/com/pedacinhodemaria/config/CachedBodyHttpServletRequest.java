package com.pedacinhodemaria.config;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * Necessário porque a verificação de assinatura HMAC (HmacAuthenticationFilter)
 * precisa ler o corpo cru da requisição ANTES do Jackson desserializar o
 * RequestBody — e um HttpServletRequest normal só permite ler o
 * InputStream uma única vez. Sem este wrapper, o filtro consumiria o
 * stream e o controller receberia um corpo vazio.
 *
 * O corpo inteiro é lido para memória uma única vez no construtor — aceitável
 * aqui porque os eventos de pagamento são payloads pequenos (poucos campos,
 * ver PaymentEventRequest), nunca uploads de arquivo.
 */
public class CachedBodyHttpServletRequest extends HttpServletRequestWrapper {

    private final byte[] cachedBody;

    public CachedBodyHttpServletRequest(HttpServletRequest request) throws IOException {
        super(request);
        this.cachedBody = request.getInputStream().readAllBytes();
    }

    public byte[] getCachedBody() {
        return cachedBody;
    }

    @Override
    public ServletInputStream getInputStream() {
        return new CachedServletInputStream(cachedBody);
    }

    @Override
    public BufferedReader getReader() {
        return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
    }

    private static final class CachedServletInputStream extends ServletInputStream {

        private final ByteArrayInputStream buffer;

        private CachedServletInputStream(byte[] contents) {
            this.buffer = new ByteArrayInputStream(contents);
        }

        @Override
        public boolean isFinished() {
            return buffer.available() == 0;
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setReadListener(ReadListener readListener) {
            throw new UnsupportedOperationException("Leitura assíncrona não é usada neste endpoint");
        }

        @Override
        public int read() {
            return buffer.read();
        }
    }
}