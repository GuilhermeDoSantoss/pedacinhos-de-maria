package com.pedacinhodemaria.modules.payment.gateway;

import org.springframework.http.HttpStatus;

/**
 * 5xx do provider, timeout, conexão recusada ou DNS — falha transitória,
 * em princípio resolveria com uma nova tentativa (não implementamos retry
 * automático nesta fase — ver javadoc de PaymentGatewayException).
 */
public class PaymentGatewayUnavailableException extends PaymentGatewayException {

    public PaymentGatewayUnavailableException(String message) {
        super(message);
    }

    @Override
    public HttpStatus getHttpStatus() {
        return HttpStatus.SERVICE_UNAVAILABLE;
    }
}