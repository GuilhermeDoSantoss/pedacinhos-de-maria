package com.pedacinhodemaria.shared.exception;

import org.springframework.http.HttpStatus;

/** O cliente não autorizou o aviso por WhatsApp para este pedido (ou o pedido é anterior ao consentimento). */
public class WhatsAppConsentRequiredException extends BusinessException {

    public WhatsAppConsentRequiredException(String orderCode) {
        super("O cliente do pedido " + orderCode + " não autorizou o aviso por WhatsApp. Nada foi enviado.");
    }

    @Override
    public HttpStatus getHttpStatus() {
        return HttpStatus.UNPROCESSABLE_ENTITY;
    }
}
