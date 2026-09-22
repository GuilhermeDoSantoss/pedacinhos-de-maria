package com.pedacinhodemaria.modules.payment.service;

import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.dto.PaymentResponse;
import com.pedacinhodemaria.modules.payment.mapper.PaymentMapper;
import com.pedacinhodemaria.modules.payment.repository.PaymentRepository;
import com.pedacinhodemaria.shared.exception.PaymentNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
@RequiredArgsConstructor
public class GetPaymentUseCase {

    private final PaymentRepository paymentRepository;
    private final PaymentMapper paymentMapper;

    /** Usado pelo cliente (polling) para consultar o pagamento mais recente do pedido, via orderCode. */
    public PaymentResponse getLatestByOrderCode(String orderCode) {
        List<Payment> attempts = paymentRepository.findByOrderCodeOrderByCreatedAtDesc(orderCode);
        Payment latest = attempts.stream().findFirst()
                .orElseThrow(() -> new PaymentNotFoundException(orderCode));
        return paymentMapper.toResponse(latest);
    }
}
