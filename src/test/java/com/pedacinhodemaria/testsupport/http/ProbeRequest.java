package com.pedacinhodemaria.testsupport.http;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequestWrapper;
import org.springframework.mock.web.MockHttpServletRequest;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * Request de teste que controla o Content-Length declarado (-1 simula chunked) e conta quantos
 * bytes foram realmente lidos do corpo, para provar "rejeitou sem ler" e "leu no máximo limite + 1".
 */
public final class ProbeRequest extends HttpServletRequestWrapper {

    private final MockHttpServletRequest delegate;
    private final CountingInput input;
    private final long declaredLength;
    private boolean opened;

    public ProbeRequest(String method, String uri, InputStream source, long declaredLength) {
        this(new MockHttpServletRequest(method, uri), source, declaredLength);
    }

    private ProbeRequest(MockHttpServletRequest delegate, InputStream source, long declaredLength) {
        super(delegate);
        this.delegate = delegate;
        this.input = new CountingInput(source);
        this.declaredLength = declaredLength;
    }

    public ProbeRequest header(String name, String value) {
        delegate.addHeader(name, value);
        return this;
    }

    public boolean streamWasOpened() {
        return opened;
    }

    public long bytesServed() {
        return input.served;
    }

    @Override
    public ServletInputStream getInputStream() {
        opened = true;
        return input;
    }

    @Override
    public BufferedReader getReader() {
        opened = true;
        return new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
    }

    @Override
    public long getContentLengthLong() {
        return declaredLength;
    }

    @Override
    public int getContentLength() {
        return declaredLength > Integer.MAX_VALUE ? -1 : (int) declaredLength;
    }

    private static final class CountingInput extends ServletInputStream {

        private final InputStream source;
        private long served;

        CountingInput(InputStream source) {
            this.source = source;
        }

        @Override
        public int read() throws IOException {
            int value = source.read();
            if (value >= 0) {
                served++;
            }
            return value;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            int count = source.read(buffer, offset, length);
            if (count > 0) {
                served += count;
            }
            return count;
        }

        @Override
        public boolean isFinished() {
            return false;
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setReadListener(ReadListener readListener) {
            throw new UnsupportedOperationException();
        }
    }
}
