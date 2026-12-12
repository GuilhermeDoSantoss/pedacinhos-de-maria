package com.pedacinhodemaria.shared.exception;

import java.io.IOException;

/**
 * Lançada ao LER o corpo de uma requisição que ultrapassou o limite da rota
 * (ver RequestBodyLimitFilter). É IOException de propósito: sobe pelo stream
 * até o Jackson, que a embrulha em HttpMessageNotReadableException, e o
 * GlobalExceptionHandler a traduz em 413 em vez de 400.
 */
public class RequestBodyTooLargeException extends IOException {

    private static final long serialVersionUID = 1L;

    private final long limitBytes;

    public RequestBodyTooLargeException(long limitBytes) {
        super("Corpo da requisição excede o limite de " + limitBytes + " bytes");
        this.limitBytes = limitBytes;
    }

    public long getLimitBytes() {
        return limitBytes;
    }
}
