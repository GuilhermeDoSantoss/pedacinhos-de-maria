package com.pedacinhodemaria.shared.exception;

import org.springframework.http.HttpStatus;

/** O aviso deste pedido já foi aceito pelo WhatsApp ou há outro envio em andamento. */
public class ReadyNotificationConflictException extends BusinessException {

    public ReadyNotificationConflictException(String orderCode) {
        super("O aviso do pedido " + orderCode + " já foi enviado ou está sendo enviado");
    }

    @Override
    public HttpStatus getHttpStatus() {
        return HttpStatus.CONFLICT;
    }
}
