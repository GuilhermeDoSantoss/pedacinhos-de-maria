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
     * Consulta o estado atual da cobrança no provedor. É a fonte autoritativa: o corpo de um webhook ou
     * um status vindo do navegador não é prova de pagamento, de expiração nem de cancelamento.
     */
    PaymentGatewayStatus fetchPayment(String providerTransactionId);

    /**
     * Pede o cancelamento de uma cobrança pendente e devolve o estado resultante, sempre confirmado por
     * consulta: se ela já não podia ser cancelada (paga ou já encerrada), devolve o estado real. Lança
     * PaymentGatewayException quando não é possível saber o estado; nesse caso a cobrança deve ser tratada
     * como ainda pagável.
     */
    PaymentGatewayStatus cancelPayment(String providerTransactionId);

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
