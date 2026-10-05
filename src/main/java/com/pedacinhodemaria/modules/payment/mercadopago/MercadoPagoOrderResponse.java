package com.pedacinhodemaria.modules.payment.gateway.mercadopago;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * Resposta de POST /v1/orders — campos mapeados a partir da documentação
 * oficial pesquisada na Fase 3.1. @JsonIgnoreProperties(ignoreUnknown =
 * true) em todos os níveis porque a resposta real tem bem mais campos do
 * que usamos (status/status_detail no nível da order, por exemplo — não
 * precisamos deles para montar PaymentGatewayResponse).
 *
 * ⚠️ MENOR CONFIANÇA, A CONFIRMAR NA PRIMEIRA CHAMADA DE SANDBOX: a
 * localização exata de qr_code dentro de payment_method. Se a resposta
 * real tiver outra estrutura, o ajuste fica isolado a esta classe — nunca
 * se propaga para PaymentGatewayResponse, Payment ou qualquer camada acima.
 *
 * expiresAt NÃO é lido de nenhum campo desta resposta — é calculado pelo
 * adapter a partir da duração que NÓS enviamos em expiration_time (ver
 * MercadoPagoPaymentGateway), evitando depender de um nome de campo de
 * resposta ainda não confirmado para algo que já controlamos no request.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record MercadoPagoOrderResponse(
        String id,
        Transactions transactions
) {

    public PaymentItem firstPayment() {
        if (transactions == null || transactions.payments() == null || transactions.payments().isEmpty()) {
            // Deixado estourar sem tradução para PaymentGatewayException de
            // propósito: uma resposta 2xx sem nenhum payment é uma forma
            // inesperada que merece investigação manual imediata (visível
            // como 500 via GlobalExceptionHandler), não um erro de negócio
            // silenciosamente classificado em alguma das categorias conhecidas.
            throw new IllegalStateException(
                    "Resposta do Mercado Pago sem nenhum payment em transactions.payments");
        }
        return transactions.payments().get(0);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Transactions(List<PaymentItem> payments) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PaymentItem(
            String id,
            @JsonProperty("payment_method") PaymentMethod paymentMethod
    ) {
        public String qrCode() {
            return paymentMethod != null ? paymentMethod.qrCode() : null;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PaymentMethod(
            @JsonProperty("qr_code") String qrCode,
            @JsonProperty("qr_code_base64") String qrCodeBase64
    ) {
    }
}