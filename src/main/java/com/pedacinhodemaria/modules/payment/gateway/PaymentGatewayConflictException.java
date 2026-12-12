package com.pedacinhodemaria.modules.payment.gateway;

import org.springframework.http.HttpStatus;

/**
 * 409 do provider. Depende da operação:
 * <ul>
 *   <li>Criação: a X-Idempotency-Key já foi usada em uma requisição anterior
 *       (idempotency_key_already_used). A order dessa requisição pode existir
 *       e ser paga. A orientação genérica do provedor é gerar outra chave;
 *       aqui isso criaria uma SEGUNDA cobrança para o mesmo paymentId, então
 *       nunca deve ser feito. O caminho seguro é recuperar a order da
 *       tentativa original.</li>
 *   <li>Cancelamento: a order não está em estado que aceite cancelar (já paga
 *       ou já encerrada). O adapter absorve este caso e consulta o estado
 *       real.</li>
 * </ul>
 * Diferente de PaymentConcurrencyException (concorrência interna no Mongo,
 * Fase 1/2) — este 409 é sobre o estado ou a chave no provider, não entre
 * duas escritas concorrentes no nosso banco.
 */
public class PaymentGatewayConflictException extends PaymentGatewayException {

    public PaymentGatewayConflictException(String message) {
        super(message);
    }

    @Override
    public HttpStatus getHttpStatus() {
        return HttpStatus.CONFLICT;
    }
}
