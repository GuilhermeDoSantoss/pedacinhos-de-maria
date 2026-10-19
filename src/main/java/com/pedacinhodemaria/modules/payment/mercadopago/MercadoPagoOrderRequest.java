package com.pedacinhodemaria.modules.payment.gateway.mercadopago;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.List;

/**
 * Corpo de POST /v1/orders para uma cobrança PIX, conforme a documentação
 * oficial atual do Mercado Pago (Orders API). Valores monetários são
 * strings com 2 casas; expiration_time vai DENTRO de cada payment; payer.email
 * é obrigatório para a API.
 *
 * externalReference carrega o nosso paymentId (não o orderCode): é o valor
 * que o webhook devolve e que a Webhook Lambda já espera (docs/contracts.md).
 *
 * Aceito pelo sandbox real (MercadoPagoSandboxSmokeIT), inclusive
 * expiration_time no formato ISO-8601 de duração.
 */
public record MercadoPagoOrderRequest(
        String type,
        @JsonProperty("total_amount") String totalAmount,
        @JsonProperty("external_reference") String externalReference,
        @JsonProperty("processing_mode") String processingMode,
        Transactions transactions,
        @JsonInclude(JsonInclude.Include.NON_NULL) Payer payer
) {

    public static MercadoPagoOrderRequest forPix(String paymentId, BigDecimal amount, Duration expiration,
                                                 String payerEmail, String payerFirstName) {
        String money = toMoney(amount);
        PaymentItem payment = new PaymentItem(money, new PaymentMethod("pix", "bank_transfer"), expiration.toString());
        return new MercadoPagoOrderRequest(
                "online",
                money,
                paymentId,
                "automatic",
                new Transactions(List.of(payment)),
                Payer.of(payerEmail, payerFirstName)
        );
    }

    /**
     * UNNECESSARY: um valor com mais de 2 casas lança ArithmeticException em
     * vez de ser arredondado em silêncio — dinheiro nunca é alterado sem aviso.
     */
    private static String toMoney(BigDecimal amount) {
        return amount.setScale(2, RoundingMode.UNNECESSARY).toPlainString();
    }

    public record Transactions(List<PaymentItem> payments) {
    }

    public record PaymentItem(
            String amount,
            @JsonProperty("payment_method") PaymentMethod paymentMethod,
            @JsonProperty("expiration_time") String expirationTime
    ) {
    }

    public record PaymentMethod(String id, String type) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Payer(String email, @JsonProperty("first_name") String firstName) {

        /** Sem e-mail não há payer: a API o exige, então enviar só o nome seria inútil. */
        static Payer of(String email, String firstName) {
            if (email == null || email.isBlank()) {
                return null;
            }
            return new Payer(email, firstName == null || firstName.isBlank() ? null : firstName);
        }
    }
}
