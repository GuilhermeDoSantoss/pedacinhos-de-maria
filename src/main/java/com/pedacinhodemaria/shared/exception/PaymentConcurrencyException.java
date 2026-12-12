package com.pedacinhodemaria.shared.exception;

import org.springframework.http.HttpStatus;

/**
 * Lançada quando ProcessPaymentEventUseCase esgota as tentativas de
 * atualização condicional de um Payment por corrida persistente com outra
 * escrita concorrente (ver javadoc de ProcessPaymentEventUseCase). 409
 * Conflict — o chamador (um consumer, em fase futura) deve tratar isso como
 * transitório e retentar a entrega da mensagem.
 */
public class PaymentConcurrencyException extends BusinessException {

    public PaymentConcurrencyException(String paymentId) {
        super("Não foi possível atualizar o pagamento " + paymentId + " por concorrência — tente novamente");
    }

    @Override
    public HttpStatus getHttpStatus() {
        return HttpStatus.CONFLICT;
    }
}
