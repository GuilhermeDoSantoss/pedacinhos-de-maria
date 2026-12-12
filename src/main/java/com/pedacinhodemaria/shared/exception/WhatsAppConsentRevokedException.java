package com.pedacinhodemaria.shared.exception;

import org.springframework.http.HttpStatus;

/** O número do cliente está no registro de quem pediu para não receber avisos por WhatsApp. */
public class WhatsAppConsentRevokedException extends BusinessException {

    public WhatsAppConsentRevokedException(String orderCode) {
        super("O cliente do pedido " + orderCode + " pediu para não receber avisos por WhatsApp. Nada foi enviado.");
    }

    @Override
    public HttpStatus getHttpStatus() {
        return HttpStatus.UNPROCESSABLE_ENTITY;
    }
}
