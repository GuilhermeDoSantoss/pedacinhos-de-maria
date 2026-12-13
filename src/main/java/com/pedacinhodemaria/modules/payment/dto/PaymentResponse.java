package com.pedacinhodemaria.modules.payment.dto;

import com.pedacinhodemaria.modules.order.domain.PaymentMethod;
import com.pedacinhodemaria.modules.payment.domain.PaymentStatus;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * SUPOSIÇÃO A CONFIRMAR: não recebi OrderResponse.java real, só o inferi
 * via testes de OrderController/OrderMapper. Modelei este DTO como
 * independente (não embutindo nem referenciando OrderResponse), seguindo o
 * princípio de que Payment não conhece detalhes do Order além do
 * orderCode. Se o padrão real do projeto for diferente, o ajuste é
 * isolado a este arquivo.
 */
public record PaymentResponse(
        String paymentId,
        String orderCode,
        PaymentMethod paymentMethod,
        BigDecimal amount,
        PaymentStatus status,
        String qrCode,
        String copyPaste,
        boolean reviewRequired,
        Instant expiresAt,
        Instant createdAt,
        String checkoutUrl
) {

    public PaymentResponse(String paymentId, String orderCode, PaymentMethod paymentMethod, BigDecimal amount,
                           PaymentStatus status, String qrCode, String copyPaste, boolean reviewRequired,
                           Instant expiresAt, Instant createdAt) {
        this(paymentId, orderCode, paymentMethod, amount, status, qrCode, copyPaste, reviewRequired, expiresAt,
                createdAt, null);
    }
}
