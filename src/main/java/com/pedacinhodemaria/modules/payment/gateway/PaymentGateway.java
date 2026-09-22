package com.pedacinhodemaria.modules.payment.gateway;

/**
 * Porta de saída para o provedor de pagamento externo. A camada de
 * aplicação (use cases) conhece esta interface; só um adapter concreto
 * (fase futura) sabe o que é HTTP, AWS, ou qual provider está por trás.
 * O domínio (Payment) nunca depende disto.
 */
public interface PaymentGateway {

    PaymentGatewayResponse createPayment(PaymentGatewayRequest request);
}
