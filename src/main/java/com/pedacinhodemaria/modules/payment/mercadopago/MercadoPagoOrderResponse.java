package com.pedacinhodemaria.modules.payment.gateway.mercadopago;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.Optional;

/**
 * Resposta de POST /v1/orders (criação) e de GET /v1/orders/{id} (consulta).
 * @JsonIgnoreProperties(ignoreUnknown = true) em todos os níveis: só lemos o que o adapter usa.
 *
 * Criação: id da order e, por payment, id, date_of_expiration, qr_code e qr_code_base64.
 * Consulta: external_reference, total_amount, currency, status e status_detail, que o adapter traduz para
 * PaymentGatewayStatus. Todos podem vir nulos; quem decide se a ausência invalida a resposta é o adapter.
 *
 * Order ID (id da order) e Payment ID (id dentro de transactions.payments) são
 * identificadores distintos; o adapter usa o da order como providerTransactionId.
 *
 * total_amount é lido como texto (o provedor o envia como string) e interpretado como valor pelo adapter,
 * que rejeita o que não for número.
 *
 * date_of_expiration é lido de transactions.payments[0] e interpretado como
 * ISO-8601 com offset pelo adapter; a documentação publicada não o lista, então
 * o smoke test (MercadoPagoSandboxSmokeIT) falha se ele não estiver nesse caminho.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record MercadoPagoOrderResponse(
        String id,
        @JsonProperty("external_reference") String externalReference,
        @JsonProperty("total_amount") String totalAmount,
        String currency,
        String status,
        @JsonProperty("status_detail") String statusDetail,
        Transactions transactions
) {

    /** Vazio quando a order veio sem payments (ex.: ainda em processamento assíncrono). */
    public Optional<PaymentItem> firstPayment() {
        if (transactions == null || transactions.payments() == null || transactions.payments().isEmpty()) {
            return Optional.empty();
        }
        return Optional.ofNullable(transactions.payments().get(0));
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Transactions(List<PaymentItem> payments) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PaymentItem(
            String id,
            @JsonProperty("date_of_expiration") String dateOfExpiration,
            @JsonProperty("payment_method") PaymentMethod paymentMethod
    ) {
        /** Texto "copia e cola" do PIX. */
        public String qrCode() {
            return paymentMethod != null ? paymentMethod.qrCode() : null;
        }

        /** Imagem do QR code em base64 (sem prefixo data:). */
        public String qrCodeBase64() {
            return paymentMethod != null ? paymentMethod.qrCodeBase64() : null;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PaymentMethod(
            @JsonProperty("qr_code") String qrCode,
            @JsonProperty("qr_code_base64") String qrCodeBase64
    ) {
    }
}
