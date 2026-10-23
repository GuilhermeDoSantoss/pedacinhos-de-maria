package com.pedacinhodemaria.shared.exception;

import org.springframework.http.HttpStatus;

public class InvalidPaymentModeException extends BusinessException {

    public InvalidPaymentModeException(String message) {
        super(message);
    }

    @Override
    public HttpStatus getHttpStatus() {
        return HttpStatus.BAD_REQUEST;
    }
}