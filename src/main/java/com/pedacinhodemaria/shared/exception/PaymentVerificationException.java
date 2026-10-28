package com.pedacinhodemaria.shared.exception;

import org.springframework.http.HttpStatus;

/**
 * O provedor não confirmou o que um evento afirmava sobre o pagamento: referência, valor ou moeda divergentes,
 * ou estado diferente do informado (inclusive ainda pendente). Nada é aplicado ao Payment nem ao pedido.
 *
 * 409 Conflict, como PaymentConcurrencyException: a Consumer trata como falha a reentregar até a DLQ, e a
 * confirmação pode chegar numa tentativa posterior. Estende BusinessException diretamente, e não
 * PaymentGatewayException, porque o provedor respondeu normalmente; quem discorda é a informação do evento.
 * A mensagem não carrega nenhum dado do provedor.
 */
public class PaymentVerificationException extends BusinessException {

    public PaymentVerificationException(String paymentId) {
        super("Não foi possível confirmar o pagamento " + paymentId + " junto ao provedor");
    }

    @Override
    public HttpStatus getHttpStatus() {
        return HttpStatus.CONFLICT;
    }
}
