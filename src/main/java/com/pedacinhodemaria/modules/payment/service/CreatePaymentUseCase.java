// CAMINHO: src/main/java/com/pedacinhodemaria/modules/payment/service/CreatePaymentUseCase.java
package com.pedacinhodemaria.modules.payment.service;

import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.PaymentMethod;
import com.pedacinhodemaria.modules.order.repository.OrderRepository;
import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.domain.PaymentStatus;
import com.pedacinhodemaria.modules.payment.dto.PaymentResponse;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGateway;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayRequest;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayResponse;
import com.pedacinhodemaria.modules.payment.mapper.PaymentMapper;
import com.pedacinhodemaria.modules.payment.repository.PaymentRepository;
import com.pedacinhodemaria.shared.exception.OrderNotFoundException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Cria uma tentativa de pagamento para um pedido, ou devolve a tentativa
 * ativa existente (idempotência de criação — ver classe Payment).
 *
 * Camada: application. Não conhece detalhes do provider por trás de
 * PaymentGateway, nem AWS/HTTP.
 *
 * Não altera nada em Order (nenhum write) — só lê o pedido para derivar o
 * valor a cobrar. A confirmação do pedido quando o pagamento chega a PAID
 * é responsabilidade de outra camada, fora deste use case.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class CreatePaymentUseCase {

    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;
    private final PaymentGateway paymentGateway;
    private final PaymentMapper paymentMapper;

    public PaymentResponse execute(String orderCode) {
        Order order = orderRepository.findByOrderCode(orderCode)
                .orElseThrow(() -> new OrderNotFoundException(orderCode));

        Payment existingActive = findActivePayment(orderCode);
        if (existingActive != null) {
            log.info("Pagamento ativo já existe para o pedido {} — devolvendo a tentativa existente", orderCode);
            return paymentMapper.toResponse(existingActive);
        }

        String paymentId = UUID.randomUUID().toString();
        PaymentGatewayResponse gatewayResponse = paymentGateway.createPayment(
                new PaymentGatewayRequest(paymentId, order.getTotalPrice()));

        Instant now = Instant.now();
        Payment payment = Payment.builder()
                .paymentId(paymentId)
                .orderCode(orderCode)
                .paymentMethod(PaymentMethod.PIX)
                .amount(order.getTotalPrice())
                .status(PaymentStatus.PENDING)
                .provider(paymentGateway.providerName())
                .providerTransactionId(gatewayResponse.providerTransactionId())
                .qrCode(gatewayResponse.qrCode())
                .copyPaste(gatewayResponse.copyPaste())
                .expiresAt(gatewayResponse.expiresAt())
                .createdAt(now)
                .updatedAt(now)
                .build();

        Payment saved = persistNewAttempt(payment, orderCode);
        log.info("Pagamento {} criado para o pedido {} — valor: {}", saved.getPaymentId(), orderCode, saved.getAmount());

        return paymentMapper.toResponse(saved);
    }

    private Payment findActivePayment(String orderCode) {
        List<Payment> attempts = paymentRepository.findByOrderCodeOrderByCreatedAtDesc(orderCode);
        return attempts.stream()
                .filter(Payment::isActive)
                .findFirst()
                .orElse(null);
    }

    /**
     * O índice único parcial (order_code_active_unique, ver
     * MongoIndexInitializer) é a garantia real contra duas criações
     * concorrentes — a checagem acima (findActivePayment) fecha a janela na
     * maioria dos casos, mas não elimina a corrida entre "checar" e
     * "salvar". Se o índice rejeitar por já existir um ativo (corrida
     * perdida), buscamos e devolvemos o que o outro request criou, em vez
     * de propagar erro ao cliente.
     */
    private Payment persistNewAttempt(Payment payment, String orderCode) {
        try {
            return paymentRepository.save(payment);
        } catch (DuplicateKeyException ex) {
            log.warn("Corrida na criação de pagamento para o pedido {} — devolvendo tentativa concorrente", orderCode);
            Payment concurrent = findActivePayment(orderCode);
            if (concurrent == null) {
                // Situação extremamente improvável (a corrida que causou o
                // DuplicateKeyException já teria deixado um ativo) — não
                // escondemos o erro original se isso acontecer.
                throw ex;
            }
            return concurrent;
        }
    }
}
