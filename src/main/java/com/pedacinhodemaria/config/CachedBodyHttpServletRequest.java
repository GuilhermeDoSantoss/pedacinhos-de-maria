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
 * O corpo é lido para memória uma única vez no construtor, com um TETO de
 * bytes (maxBytes). Os eventos de pagamento são payloads pequenos (ver
 * PaymentEventRequest), nunca uploads de arquivo; o teto garante que um
 * cliente — inclusive um não autenticado, já que a leitura acontece antes
 * da verificação da assinatura — não consiga forçar uma alocação
 * proporcional ao tamanho do que ele decidir enviar, com ou sem
 * Content-Length (inclusive Transfer-Encoding: chunked).
 *
 * Os bytes guardados são exatamente os recebidos: nada é decodificado,
 * normalizado nem reserializado, preservando a base da assinatura HMAC.
 */
public class CachedBodyHttpServletRequest extends HttpServletRequestWrapper {

    private final byte[] cachedBody;

    /**
     * @param maxBytes teto do corpo, em bytes; deve ser positivo e menor que Integer.MAX_VALUE
     * @throws BodyTooLargeException se o corpo tiver mais de maxBytes bytes. No máximo
     *                               maxBytes + 1 bytes são lidos do stream original.
     */
    public CachedBodyHttpServletRequest(HttpServletRequest request, int maxBytes) throws IOException {
        super(request);
        if (maxBytes <= 0 || maxBytes == Integer.MAX_VALUE) {
            throw new IllegalArgumentException("maxBytes deve estar entre 1 e Integer.MAX_VALUE - 1");
        }
        byte[] body = request.getInputStream().readNBytes(maxBytes + 1);
        if (body.length > maxBytes) {
            throw new BodyTooLargeException(maxBytes);
        }
        this.cachedBody = body;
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

    /** Sinaliza corpo acima do teto; é IOException para não alterar a assinatura dos métodos que o leem. */
    public static final class BodyTooLargeException extends IOException {

        private static final long serialVersionUID = 1L;

        private final int maxBytes;

        public BodyTooLargeException(int maxBytes) {
            super("Corpo da requisição excede o limite de " + maxBytes + " bytes");
            this.maxBytes = maxBytes;
        }

        public int getMaxBytes() {
            return maxBytes;
        }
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