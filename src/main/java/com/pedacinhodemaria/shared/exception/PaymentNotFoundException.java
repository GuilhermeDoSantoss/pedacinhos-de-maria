package com.pedacinhodemaria.shared.exception;

import org.springframework.http.HttpStatus;

public class PaymentNotFoundException extends BusinessException {

    public PaymentNotFoundException(String identifier) {
        super("Pagamento não encontrado: " + identifier);
    }

    @Override
    public HttpStatus getHttpStatus() {
        return HttpStatus.NOT_FOUND;
    }
}
