package com.pedacinhodemaria.modules.payment.gateway;

import org.springframework.http.HttpStatus;

/**
 * Resultado AMBÍGUO da chamada ao provider: 5xx, timeout, conexão recusada,
 * DNS, e também qualquer 4xx não classificado como outro tipo (408, 423, 425,
 * 402, 418...). Em todos esses casos o provider pode ter processado a
 * requisição sem que a resposta chegasse (ou com um status que não descreve
 * o resultado real), então esta exceção não prova que a cobrança existe nem
 * que não existe. Quem a recebe na criação deve tratar a cobrança como
 * possivelmente existente e pagável, e qualquer repetição precisa reutilizar
 * a mesma chave de idempotência. Nunca gerar outra chave por causa dela.
 *
 * Não implementamos retry automático nesta fase — ver javadoc de
 * PaymentGatewayException.
 */
public class PaymentGatewayUnavailableException extends PaymentGatewayException {

    public PaymentGatewayUnavailableException(String message) {
        super(message);
    }

    @Override
    public HttpStatus getHttpStatus() {
        return HttpStatus.SERVICE_UNAVAILABLE;
    }
}
