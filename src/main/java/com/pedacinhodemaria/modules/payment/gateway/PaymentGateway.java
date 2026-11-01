package com.pedacinhodemaria.modules.payment.gateway;

/**
 * Porta de saída para o provedor de pagamento externo. A camada de
 * aplicação (use cases) conhece esta interface; só um adapter concreto
 * sabe o que é HTTP, AWS, ou qual provider está por trás. O domínio
 * (Payment) nunca depende disto.
 */
public interface PaymentGateway {

    /**
     * Cria a cobrança no provedor. Uma exceção desta chamada NÃO prova, por si só, que nenhuma cobrança foi
     * criada: o provedor pode ter processado a requisição e a resposta não ter chegado. Só
     * PaymentGatewayValidationException indica rejeição HTTP da requisição, e mesmo ela não autoriza sozinha
     * a decisão financeira de encerrar a tentativa e criar outra com novo paymentId. Essa decisão pertence à
     * camada de aplicação, com evidência adicional. Qualquer outra exceção significa que a cobrança pode
     * existir e pode ser paga.
     *
     * request.paymentId() é também a chave de idempotência e é ESTÁVEL por reserva: a mesma reserva sempre
     * envia o mesmo paymentId e o mesmo valor. Por quanto tempo o provedor retém essa chave para o PIX online
     * não está comprovado; repetir a chamada depois desse prazo pode criar outra cobrança. Quem repete decide
     * isso (ver PaymentCreationPolicy), nunca este adapter.
     */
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
     * "MERCADOPAGO") — usado por PaymentChargeCreator para preencher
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
