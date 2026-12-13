package com.pedacinhodemaria.shared.exception;

import org.springframework.http.HttpStatus;

/** O aviso de "pedido pronto" só pode ser enviado com o pedido em READY. */
public class OrderNotReadyForNotificationException extends BusinessException {

    public OrderNotReadyForNotificationException(String orderCode) {
        super("O aviso por WhatsApp só pode ser enviado quando o pedido " + orderCode + " estiver pronto");
    }

    @Override
    public HttpStatus getHttpStatus() {
        return HttpStatus.CONFLICT;
    }
}
