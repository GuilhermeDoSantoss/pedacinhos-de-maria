package com.pedacinhodemaria.shared.exception;

import org.springframework.http.HttpStatus;

/**
 * Pode já ter havido um envio para este pedido (aceito antes, resultado não confirmado ou tentativa
 * abandonada). Repetir exige confirmação explícita (confirmResend=true), depois de conferir com o cliente.
 *
 * Responde 428 (Precondition Required) e não 409 de propósito: o corpo de erro da API só tem texto, e o
 * Kitchen Dashboard precisa distinguir "peça confirmação ao funcionário" (428) dos conflitos que nenhuma
 * confirmação resolve, como envio em andamento ou pedido fora de READY (409), sem depender do texto.
 */
public class ReadyNotificationConfirmationRequiredException extends BusinessException {

    public ReadyNotificationConfirmationRequiredException(String orderCode) {
        super("O aviso do pedido " + orderCode + " pode já ter sido enviado. Confira com o cliente e, "
                + "se for repetir, confirme o reenvio (confirmResend=true).");
    }

    @Override
    public HttpStatus getHttpStatus() {
        return HttpStatus.PRECONDITION_REQUIRED;
    }
}
