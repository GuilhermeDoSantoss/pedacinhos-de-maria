package com.pedacinhodemaria.modules.payment.gateway;

import org.springframework.http.HttpStatus;

/**
 * O provider rejeitou a requisição como malformada (400/404/422) — seja
 * por um campo que montamos errado, seja por um recurso que não existe.
 * Determinístico: reenviar o mesmo corpo nunca muda o resultado.
 */
public class PaymentGatewayValidationException extends PaymentGatewayException {

    public PaymentGatewayValidationException(String message) {
        super(message);
    }

    @Override
    public HttpStatus getHttpStatus() {
        return HttpStatus.BAD_GATEWAY;
    }
}