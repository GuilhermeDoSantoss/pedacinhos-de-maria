package com.pedacinhodemaria.modules.payment.gateway.mercadopago;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;

/**
 * Corpo de POST /v1/orders para uma cobrança PIX — construído a partir da
 * documentação oficial do Mercado Pago (Orders API) pesquisada na Fase
 * 3.1 (discovery). AINDA NÃO validado contra uma chamada real de sandbox
 * — nenhuma chamada real foi feita até agora (Fase 3.2 é só preparação).
 *
 * externalReference carrega o nosso paymentId — não o orderCode. É o
 * valor que o webhook do Mercado Pago ecoa de volta (confirmado na
 * documentação), e é exatamente o campo que a Webhook Lambda da Fase 2 já
 * espera encontrar ali (ver eventNormalizer.ts e docs/contracts.md) —
 * usar orderCode aqui exigiria reabrir o contrato da Fase 2 sem necessidade.
 */
public record MercadoPagoOrderRequest(
        String type,
        @JsonProperty("external_reference") String externalReference,
        Transactions transactions,
        @JsonProperty("expiration_time") String expirationTime
) {

    public static MercadoPagoOrderRequest forPix(String paymentId, BigDecimal amount, Duration expiration) {
        return new MercadoPagoOrderRequest(
                "online",
                paymentId,
                new Transactions(List.of(new PaymentItem(amount, new PaymentMethod("pix", "bank_transfer")))),
                expiration.toString()
        );
    }

    public record Transactions(List<PaymentItem> payments) {
    }

    public record PaymentItem(
            BigDecimal amount,
            @JsonProperty("payment_method") PaymentMethod paymentMethod
    ) {
    }

    public record PaymentMethod(String id, String type) {
    }
}