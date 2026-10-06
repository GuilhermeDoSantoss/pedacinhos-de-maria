// CAMINHO: src/main/java/com/pedacinhodemaria/modules/payment/gateway/PaymentGateway.java
package com.pedacinhodemaria.modules.payment.gateway;

/**
 * Porta de saída para o provedor de pagamento externo. A camada de
 * aplicação (use cases) conhece esta interface; só um adapter concreto
 * sabe o que é HTTP, AWS, ou qual provider está por trás. O domínio
 * (Payment) nunca depende disto.
 */
public interface PaymentGateway {

    PaymentGatewayResponse createPayment(PaymentGatewayRequest request);

    /**
     * Nome do provider que esta implementação representa (ex.: "SANDBOX",
     * "MERCADOPAGO") — usado por CreatePaymentUseCase para preencher
     * Payment.provider.
     *
     * Existe para que o valor persistido nunca possa divergir de qual
     * gateway está realmente ativo: antes deste método, CreatePaymentUseCase
     * tinha uma constante própria ("SANDBOX") hardcoded, independente de
     * qual PaymentGateway estava de fato injetado — com um adapter real
     * ativo, isso deixaria o dado persistido semanticamente errado. Derivar
     * o nome da própria instância ativa elimina essa segunda fonte de
     * verdade, sem precisar ler a mesma property de seleção de bean
     * (app.payment.provider) em dois lugares desacoplados.
     */
    String providerName();
}
