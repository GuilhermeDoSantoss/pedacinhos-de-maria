package com.pedacinhodemaria.modules.payment.gateway.mercadopago;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;

/**
 * Corpo de POST /v1/orders para o Checkout Pro via Orders API (type=online, processing_mode=manual): o cliente
 * é redirecionado ao checkout_url do Mercado Pago e conclui o pagamento lá.
 *
 * <p>Não existe payer neste contrato: o objeto é omitido por inteiro (se fosse enviado, payer.email passaria a
 * ser obrigatório) e nenhum dado pessoal do cliente sai do sistema. Também não enviamos description nem dados do
 * pedido: o único item tem título fixo e o valor total calculado pelo backend, que é a soma exigida pela API.
 *
 * <p>external_reference carrega o nosso paymentId, o mesmo valor que o webhook devolve. Valores monetários são
 * strings com duas casas. config.online define para onde o comprador volta e config.payment_method restringe os
 * tipos de meio de pagamento oferecidos.
 */
public record MercadoPagoOrderRequest(
        String type,
        @JsonProperty("processing_mode") String processingMode,
        @JsonProperty("total_amount") String totalAmount,
        @JsonProperty("external_reference") String externalReference,
        @JsonProperty("expiration_time") String expirationTime,
        List<Item> items,
        Config config
) {

    public static MercadoPagoOrderRequest forCheckoutPro(String paymentId, BigDecimal amount, Duration expiration,
                                                         String itemTitle, String returnUrl,
                                                         List<String> notAllowedTypes) {
        return forCheckoutPro(paymentId, amount, expiration, itemTitle, returnUrl, notAllowedTypes, List.of());
    }

    public static MercadoPagoOrderRequest forCheckoutPro(String paymentId, BigDecimal amount, Duration expiration,
                                                         String itemTitle, String returnUrl,
                                                         List<String> notAllowedTypes, List<String> notAllowedIds) {
        String money = toMoney(amount);
        return new MercadoPagoOrderRequest(
                "online",
                "manual",
                money,
                paymentId,
                expiration.toString(),
                List.of(new Item(itemTitle, money, 1)),
                new Config(
                        new Online(returnUrl, returnUrl, returnUrl, "all"),
                        new PaymentMethodRestrictions(List.copyOf(notAllowedTypes), List.copyOf(notAllowedIds))));
    }

    /** Lista separada por vírgula, sem vazios nem repetidos, na ordem informada. */
    public static List<String> parseTypes(String csv) {
        if (csv == null) {
            return List.of();
        }
        return Arrays.stream(csv.split(",")).map(String::trim).filter(value -> !value.isEmpty()).distinct().toList();
    }

    /** Mais de duas casas lança ArithmeticException em vez de ser arredondado: dinheiro nunca muda em silêncio. */
    private static String toMoney(BigDecimal amount) {
        return amount.setScale(2, RoundingMode.UNNECESSARY).toPlainString();
    }

    public record Item(String title, @JsonProperty("unit_price") String unitPrice, int quantity) {
    }

    public record Config(Online online, @JsonProperty("payment_method") PaymentMethodRestrictions paymentMethod) {
    }

    public record Online(
            @JsonProperty("success_url") String successUrl,
            @JsonProperty("failure_url") String failureUrl,
            @JsonProperty("pending_url") String pendingUrl,
            @JsonProperty("auto_return") String autoReturn
    ) {
    }

    /** not_allowed_ids só vai ao provedor quando há ids a excluir (por exemplo, outro método de bank_transfer). */
    public record PaymentMethodRestrictions(
            @JsonProperty("not_allowed_types") List<String> notAllowedTypes,
            @JsonProperty("not_allowed_ids") @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> notAllowedIds
    ) {
    }
}
