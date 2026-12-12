package com.pedacinhodemaria.modules.payment.gateway;

import com.pedacinhodemaria.modules.payment.domain.PaymentEventType;

import java.math.BigDecimal;

/**
 * Estado de uma cobrança segundo o provedor, obtido por consulta (fetchPayment/cancelPayment). É a única
 * informação que pode confirmar pagamento, expiração ou cancelamento: o corpo de um webhook não conta.
 *
 * providerTransactionId: id da order no provedor (nunca o paymentId interno).
 * externalReference: a referência enviada na criação (hoje o paymentId); permite conferir que a order
 * consultada é a nossa.
 * amount: valor total da order no provedor, a ser comparado com o do Payment.
 * currency: moeda informada pelo provedor; pode ser null, e quem confirma o pagamento só rejeita uma moeda
 * informada que seja diferente de BRL.
 * state: estado traduzido para o vocabulário do domínio. PAYMENT_APPROVED, PAYMENT_FAILED, PAYMENT_EXPIRED e
 * PAYMENT_CANCELLED são finais; PROVIDER_ACCEPTED significa que a cobrança segue pendente.
 */
public record PaymentGatewayStatus(
        String providerTransactionId,
        String externalReference,
        BigDecimal amount,
        String currency,
        PaymentEventType state) {
}
