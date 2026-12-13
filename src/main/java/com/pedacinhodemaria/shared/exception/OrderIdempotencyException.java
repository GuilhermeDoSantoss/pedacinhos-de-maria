package com.pedacinhodemaria.shared.exception;

import org.springframework.http.HttpStatus;

/**
 * Problema com a chave de idempotência enviada na criação do pedido (cabeçalho Idempotency-Key).
 *
 * 400 quando a chave não tem o formato aceito; 409 quando a mesma chave já foi usada para um pedido com outro
 * conteúdo. Em nenhum dos dois casos um pedido é criado. A mensagem chega ao cliente e não carrega a chave.
 */
public class OrderIdempotencyException extends BusinessException {

    private final HttpStatus status;

    private OrderIdempotencyException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public static OrderIdempotencyException malformedKey() {
        return new OrderIdempotencyException(HttpStatus.BAD_REQUEST, "Identificador da tentativa de pedido inválido");
    }

    public static OrderIdempotencyException keyReusedWithAnotherOrder() {
        return new OrderIdempotencyException(HttpStatus.CONFLICT,
                "Esta tentativa já foi usada para outro pedido. Atualize a página e faça o pedido de novo.");
    }

    @Override
    public HttpStatus getHttpStatus() {
        return status;
    }
}
