package com.pedacinhodemaria.shared.exception;

import org.springframework.http.HttpStatus;

/**
 * A cobrança online não pode ser iniciada para este pedido no estado em que ele está: o pedido é de balcão
 * (inclusive os legados, sem paymentMode), já não aguarda pagamento, ou o pagamento dele foi estornado.
 * É uma violação de regra de negócio, não uma falha de infraestrutura nem do provedor.
 *
 * 409 Conflict: a requisição é válida e o pedido existe, mas o estado atual não permite a operação.
 * A mensagem chega ao cliente, então usa linguagem simples e não carrega detalhe interno nem dado do provedor.
 * É lançada sempre antes de qualquer escrita ou chamada ao provedor.
 */
public class PaymentNotAllowedException extends BusinessException {

    public PaymentNotAllowedException(String message) {
        super(message);
    }

    @Override
    public HttpStatus getHttpStatus() {
        return HttpStatus.CONFLICT;
    }
}