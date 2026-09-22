package com.pedacinhodemaria.modules.payment.mapper;

import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.dto.PaymentResponse;
import org.mapstruct.Mapper;

/**
 * Nenhum @Mapping explícito é necessário — todos os campos de
 * PaymentResponse têm o mesmo nome do getter correspondente em Payment
 * (paymentId, orderCode, paymentMethod, amount, status, qrCode, copyPaste,
 * reviewRequired, expiresAt, createdAt). Campos de Payment sem
 * correspondente em PaymentResponse (id, provider, providerTransactionId,
 * events, updatedAt) são ignorados automaticamente pelo MapStruct.
 */
@Mapper(componentModel = "spring")
public interface PaymentMapper {

    PaymentResponse toResponse(Payment payment);
}
