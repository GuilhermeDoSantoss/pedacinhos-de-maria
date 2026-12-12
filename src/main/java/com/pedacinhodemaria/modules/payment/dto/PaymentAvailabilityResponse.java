package com.pedacinhodemaria.modules.payment.dto;

/** Informa apenas se o PIX online pode ser oferecido agora; não revela provedor, modo nem ambiente. */
public record PaymentAvailabilityResponse(boolean onlineAvailable) {
}
