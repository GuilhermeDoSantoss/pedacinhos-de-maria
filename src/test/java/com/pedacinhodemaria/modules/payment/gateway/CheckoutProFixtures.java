package com.pedacinhodemaria.modules.payment.gateway;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.web.client.RestClient;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Respostas e construção do gateway para os testes do Checkout Pro via Orders API. */
public final class CheckoutProFixtures {

    public static final String RETURN_URL = "https://pedacinho.example.com/";
    public static final String NOT_ALLOWED_TYPES = "credit_card,debit_card,ticket,account_money,wallet";
    public static final String CHECKOUT_URL = "https://www.mercadopago.com.br/checkout/v1/redirect?pref_id=123-abc";
    public static final String ORDER_ID = "ORD01K371WBFDS4MD9JG0K8ZMECBE";
    public static final String PAYMENT_ID = "5c1e9e2a-6b3e-4b9b-9c3a-1a2b3c4d5e6f";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private CheckoutProFixtures() {
    }

    public static MercadoPagoPaymentGateway gateway(RestClient.Builder builder, String baseUrl, String token) {
        return new MercadoPagoPaymentGateway(builder, baseUrl, token, RETURN_URL, NOT_ALLOWED_TYPES);
    }

    /** Resposta de criação com tudo o que o adapter exige; cada teste sobrescreve só o campo que quer quebrar. */
    public static Map<String, Object> created() {
        Map<String, Object> order = new LinkedHashMap<>();
        order.put("id", ORDER_ID);
        order.put("type", "online");
        order.put("processing_mode", "manual");
        order.put("external_reference", PAYMENT_ID);
        order.put("total_amount", "30.90");
        order.put("currency", "BRL");
        order.put("status", "created");
        order.put("status_detail", "created");
        order.put("checkout_url", CHECKOUT_URL);
        order.put("created_date", "2026-11-05T12:00:00.000Z");
        order.put("expiration_time", "PT30M");
        return order;
    }

    /** Resposta de consulta de uma order com uma transação. */
    public static Map<String, Object> fetched(String status, String detail, String paymentStatus, String paymentDetail,
                                       String methodId, String methodType, String paidAmount) {
        Map<String, Object> order = created();
        order.put("status", status);
        order.put("status_detail", detail);
        order.remove("checkout_url");
        Map<String, Object> payment = new LinkedHashMap<>();
        payment.put("id", "PAY01");
        payment.put("amount", "30.90");
        payment.put("paid_amount", paidAmount);
        payment.put("status", paymentStatus);
        payment.put("status_detail", paymentDetail);
        if (methodId != null) {
            Map<String, Object> method = new LinkedHashMap<>();
            method.put("id", methodId);
            method.put("type", methodType);
            payment.put("payment_method", method);
        }
        order.put("transactions", Map.of("payments", List.of(payment)));
        return order;
    }

    public static Map<String, Object> approvedPix() {
        Map<String, Object> order = fetched("processed", "accredited", "processed", "accredited", "pix", "bank_transfer", "30.90");
        order.put("total_paid_amount", "30.90");
        return order;
    }

    public static String json(Map<String, Object> order) {
        try {
            return MAPPER.writeValueAsString(order);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
