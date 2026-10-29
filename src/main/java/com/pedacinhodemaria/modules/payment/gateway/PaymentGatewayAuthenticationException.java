package com.pedacinhodemaria.modules.payment.gateway;

import org.springframework.http.HttpStatus;

/**
 * Token ausente, inválido ou expirado — 401/403 do provider. Nunca se
 * resolve sozinho com retry; exige intervenção manual (rotação/configuração
 * do Access Token). 502: a falha é nossa ao falar com o upstream, não do
 * cliente que chamou nosso endpoint.
 */
public class PaymentGatewayAuthenticationException extends PaymentGatewayException {

    public PaymentGatewayAuthenticationException(String message) {
        super(message);
    }

    @Override
    public HttpStatus getHttpStatus() {
        return HttpStatus.BAD_GATEWAY;
    }
}