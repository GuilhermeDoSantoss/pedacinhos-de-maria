package com.pedacinhodemaria.modules.payment.gateway;

import org.springframework.http.HttpStatus;

/**
 * 429 do provider. Provedores costumam pedir respeito ao
 * header Retry-After — não propagamos esse valor para o nosso próprio
 * cliente nesta fase (exigiria alterar o formato de ApiError/
 * GlobalExceptionHandler, fora do escopo de "menor mudança" desta etapa).
 * Registrado como melhoria possível, não implementada agora.
 */
public class PaymentGatewayRateLimitException extends PaymentGatewayException {

    public PaymentGatewayRateLimitException(String message) {
        super(message);
    }

    @Override
    public HttpStatus getHttpStatus() {
        return HttpStatus.SERVICE_UNAVAILABLE;
    }
}