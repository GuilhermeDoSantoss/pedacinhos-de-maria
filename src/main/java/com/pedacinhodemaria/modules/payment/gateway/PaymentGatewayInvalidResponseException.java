package com.pedacinhodemaria.modules.payment.gateway;

import org.springframework.http.HttpStatus;

/**
 * O provider respondeu com sucesso (2xx), mas o corpo é inutilizável: vazio,
 * não-JSON ou sem os campos de que dependemos (id da order, qr_code).
 * Indica divergência de contrato ou order ainda em processamento assíncrono —
 * repetir a chamada não resolve; exige investigação.
 */
public class PaymentGatewayInvalidResponseException extends PaymentGatewayException {

    public PaymentGatewayInvalidResponseException(String message) {
        super(message);
    }

    @Override
    public HttpStatus getHttpStatus() {
        return HttpStatus.BAD_GATEWAY;
    }
}