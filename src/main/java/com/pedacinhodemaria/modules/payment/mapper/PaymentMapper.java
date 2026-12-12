package com.pedacinhodemaria.modules.payment.mapper;

import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.dto.PaymentResponse;
import org.mapstruct.Mapper;

import java.time.Instant;

/**
 * createdAt, na resposta, é o instante em que a cobrança ficou pronta para o cliente (readyAt), que é de
 * onde a tela conta a janela de 5 minutos; só uma tentativa sem readyAt (ainda reservada, ou anterior à
 * reserva prévia) devolve o createdAt do documento. Assim o contrato do endpoint não muda com a introdução
 * da reserva.
 *
 * Campos de Payment sem correspondente em PaymentResponse (id, provider, providerTransactionId, events,
 * updatedAt, readyAt, claim, orphanCharges, interventionReason, revision) não são expostos.
 *
 * Método default: o mapeamento é direto e explícito, sem depender de geração de código para o único
 * campo que difere.
 */
@Mapper(componentModel = "spring")
public interface PaymentMapper {

    default PaymentResponse toResponse(Payment payment) {
        if (payment == null) {
            return null;
        }
        Instant customerVisibleCreatedAt = payment.getReadyAt() != null ? payment.getReadyAt() : payment.getCreatedAt();
        return new PaymentResponse(
                payment.getPaymentId(),
                payment.getOrderCode(),
                payment.getPaymentMethod(),
                payment.getAmount(),
                payment.getStatus(),
                payment.getQrCode(),
                payment.getCopyPaste(),
                payment.isReviewRequired(),
                payment.getExpiresAt(),
                customerVisibleCreatedAt,
                payment.getCheckoutUrl());
    }
}
