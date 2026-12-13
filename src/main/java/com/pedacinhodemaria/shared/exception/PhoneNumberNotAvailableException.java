package com.pedacinhodemaria.shared.exception;

import org.springframework.http.HttpStatus;

/**
 * Lançada ao tentar enviar WhatsApp para um pedido sem telefone de contato utilizável
 * (ex.: pedido DINE_IN, em que o telefone é sempre nulo, ou número fora do formato esperado).
 * Regra de negócio: responde 422 em vez de erro interno.
 */
public class PhoneNumberNotAvailableException extends BusinessException {

    public PhoneNumberNotAvailableException(String orderCode) {
        super("Pedido " + orderCode + " não possui telefone de contato válido cadastrado");
    }

    @Override
    public HttpStatus getHttpStatus() {
        return HttpStatus.UNPROCESSABLE_ENTITY;
    }
}
