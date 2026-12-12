package com.pedacinhodemaria.testsupport.http;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Faz o papel do "controller" nos testes de transporte: conta quantas vezes foi alcançado e
 * quantas terminou de ler o corpo, e devolve "OK:{tamanho}:{sha256}" para provar que os bytes
 * chegaram intactos. Uma exceção ao ler o corpo (ex.: limite estourado) propaga ao filtro.
 */
public final class ProbeServlet extends HttpServlet {

    private static final long serialVersionUID = 1L;

    private final AtomicInteger invocations = new AtomicInteger();
    private final AtomicInteger completedReads = new AtomicInteger();

    public int invocations() {
        return invocations.get();
    }

    public int completedReads() {
        return completedReads.get();
    }

    public void reset() {
        invocations.set(0);
        completedReads.set(0);
    }

    public static String expectedBody(byte[] body) {
        return "OK:" + body.length + ":" + sha256(body);
    }

    @Override
    protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
        invocations.incrementAndGet();
        byte[] body = request.getInputStream().readAllBytes();
        completedReads.incrementAndGet();
        response.setStatus(200);
        response.setContentType("text/plain");
        response.getWriter().write(expectedBody(body));
    }

    @Override
    protected void doOptions(HttpServletRequest request, HttpServletResponse response) {
        invocations.incrementAndGet();
        response.setStatus(200);
    }

    private static String sha256(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
