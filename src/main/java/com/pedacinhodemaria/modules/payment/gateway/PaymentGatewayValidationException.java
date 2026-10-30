package com.pedacinhodemaria.modules.payment.gateway;

import org.springframework.http.HttpStatus;

/**
 * O provider rejeitou a requisição por validação HTTP (400/404/422) — seja
 * por um campo que montamos errado, seja por um recurso que não existe.
 * Para um corpo malformado, reenviar o mesmo corpo tende a repetir o resultado.
 *
 * NÃO é evidência financeira definitiva. Esta exceção diz como o provider
 * respondeu, não que nenhuma cobrança deixou de ser criada: a documentação
 * do Mercado Pago registra erro transitório de idempotência até com HTTP
 * 400, e um 404 de consulta não prova que a order nunca existiu. Quem decide
 * se uma tentativa pode ser encerrada e substituída por outra (novo
 * paymentId) é a camada de aplicação, com evidência própria; receber
 * Validation, isoladamente, não autoriza essa decisão.
 */
public class PaymentGatewayValidationException extends PaymentGatewayException {

    public PaymentGatewayValidationException(String message) {
        super(message);
    }

    @Override
    public HttpStatus getHttpStatus() {
        return HttpStatus.BAD_GATEWAY;
    }
}
