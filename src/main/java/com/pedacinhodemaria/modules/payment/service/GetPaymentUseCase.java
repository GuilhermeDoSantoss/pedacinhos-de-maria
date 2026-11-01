package com.pedacinhodemaria.modules.payment.service;

import com.pedacinhodemaria.modules.order.service.ConfirmOrderPaymentUseCase;
import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.domain.PaymentStatus;
import com.pedacinhodemaria.modules.payment.dto.PaymentResponse;
import com.pedacinhodemaria.modules.payment.mapper.PaymentMapper;
import com.pedacinhodemaria.modules.payment.repository.PaymentRepository;
import com.pedacinhodemaria.shared.exception.PaymentNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class GetPaymentUseCase {

    private final PaymentRepository paymentRepository;
    private final PaymentMapper paymentMapper;
    private final PaymentReconciliationService reconciliationService;
    private final ConfirmOrderPaymentUseCase confirmOrderPaymentUseCase;

    /**
     * Usado pelo cliente (polling) para consultar o pagamento mais recente do pedido, via orderCode.
     * Cada consulta também recupera o que o webhook ainda não entregou: reconcilia uma cobrança ativa
     * com o provedor (e reencaminha cobranças extras ainda em aberto) e, se o pagamento está PAID sem
     * pendência de revisão, garante a confirmação do
     * pedido (idempotente), o que cura o caso "pago mas ainda não liberado".
     */
    public PaymentResponse getLatestByOrderCode(String orderCode) {
        Payment latest = latestAttempt(orderCode);
        if (latest.isActive() || latest.hasUnresolvedOrphans()) {
            reconciliationService.reconcile(latest);
            latest = latestAttempt(orderCode);
        }
        if (latest.getStatus() == PaymentStatus.PAID && !latest.isReviewRequired()) {
            confirmOrderPaymentUseCase.execute(orderCode);
        }
        return paymentMapper.toResponse(latest);
    }

    private Payment latestAttempt(String orderCode) {
        return paymentRepository.findByOrderCodeOrderByCreatedAtDesc(orderCode).stream().findFirst()
                .orElseThrow(() -> new PaymentNotFoundException(orderCode));
    }
}
