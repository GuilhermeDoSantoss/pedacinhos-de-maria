package com.pedacinhodemaria.modules.payment.gateway.mercadopago;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.Optional;

/**
 * Resposta de POST /v1/orders (criação), GET /v1/orders/{id} (consulta) e do cancelamento para orders do
 * Checkout Pro. Só lemos o que o adapter usa, com @JsonIgnoreProperties(ignoreUnknown = true) em todos os níveis;
 * todos os campos podem vir nulos e quem decide se a ausência invalida a resposta é o adapter.
 *
 * <p>Criação: id, checkout_url, external_reference, total_amount, currency, created_date e expiration_time
 * (duração ISO-8601). Consulta: status e status_detail da order e, em transactions.payments[], o status, o
 * valor pago e o meio de pagamento escolhido pelo comprador (payment_method.id e payment_method.type).
 *
 * <p>total_amount e paid_amount são lidos como texto, como o provedor os envia, e interpretados pelo adapter.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record MercadoPagoOrderResponse(
        String id,
        @JsonProperty("external_reference") String externalReference,
        @JsonProperty("total_amount") String totalAmount,
        @JsonProperty("total_paid_amount") String totalPaidAmount,
        String currency,
        String status,
        @JsonProperty("status_detail") String statusDetail,
        @JsonProperty("checkout_url") String checkoutUrl,
        @JsonProperty("expiration_time") String expirationTime,
        @JsonProperty("created_date") String createdDate,
        Transactions transactions
) {

    /** A transação creditada da order, se houver: processed com status_detail accredited. */
    public Optional<PaymentItem> accreditedPayment() {
        if (transactions == null || transactions.payments() == null) {
            return Optional.empty();
        }
        return transactions.payments().stream()
                .filter(payment -> payment != null && "processed".equals(payment.status())
                        && "accredited".equals(payment.statusDetail()))
                .findFirst();
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Transactions(List<PaymentItem> payments) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PaymentItem(
            String id,
            String amount,
            @JsonProperty("paid_amount") String paidAmount,
            String status,
            @JsonProperty("status_detail") String statusDetail,
            @JsonProperty("payment_method") PaymentMethod paymentMethod
    ) {
        public String methodId() {
            return paymentMethod == null ? null : paymentMethod.id();
        }

        public String methodType() {
            return paymentMethod == null ? null : paymentMethod.type();
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PaymentMethod(String id, String type) {
    }
}
