package com.pedacinhodemaria.modules.payment.service;

import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.domain.PaymentMode;
import com.pedacinhodemaria.modules.order.repository.OrderRepository;
import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.domain.PaymentStatus;
import com.pedacinhodemaria.modules.payment.dto.PaymentResponse;
import com.pedacinhodemaria.modules.payment.mapper.PaymentMapper;
import com.pedacinhodemaria.modules.payment.repository.PaymentRepository;
import com.pedacinhodemaria.shared.exception.OrderNotFoundException;
import com.pedacinhodemaria.shared.exception.PaymentNotAllowedException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;

/**
 * Cria uma tentativa de pagamento online (PIX) para um pedido, ou devolve a tentativa existente
 * (idempotência de criação — ver classe Payment).
 *
 * ELEGIBILIDADE, nesta ordem e sempre antes de qualquer chamada ao provedor:
 * 1. Só pedido ONLINE. Pedido de balcão (inclusive legado, sem paymentMode) nunca recebe cobrança online.
 * 2. Qualquer tentativa PAID, mesmo antiga, é devolvida: o pedido já foi pago e não há segunda cobrança, nem
 *    quando a confirmação do pedido ainda não aconteceu. Uma tentativa REFUNDED impede cobrança automática.
 * 3. O pedido precisa estar em PENDING_PAYMENT. Cancelado, liberado ou entregue não aceitam cobrança.
 * 4. Com tentativa ativa, a reconciliação consulta o provedor antes de decidir: se o provedor confirmou o
 *    pagamento ou a cobrança segue ativa dentro do prazo, devolve-se essa tentativa; só uma tentativa que o
 *    provedor confirmou como encerrada permite abrir outra. Se o prazo do cliente terminou (agora >= expiresAt)
 *    e o provedor ainda não confirmou o encerramento (cancelamento incerto), nada é devolvido nem criado: a
 *    cobrança antiga pode continuar pagável, e uma segunda cobrança a duplicaria.
 *
 * RESERVA ANTES DO PROVEDOR: a tentativa nasce CREATED, persistida, antes de qualquer chamada externa; a
 * criação da cobrança, a posse da reserva, a chave de idempotência e a conclusão ficam em
 * PaymentChargeCreator. Uma reserva ativa sem cobrança identificada (resultado desconhecido) nunca é
 * substituída por outra: nem por timeout, nem por tempo, nem pela falta de providerTransactionId.
 *
 * COBRANÇA EXTRA: uma tentativa com cobrança extra em aberto ou intervenção pendente (ver
 * OrphanChargeNeutralizer) também bloqueia nova cobrança para o pedido.
 *
 * PRAZO e COBRANÇA JÁ VENCIDA: ver PaymentChargeCreator.
 *
 * Camada: application. Não conhece detalhes do provider por trás de PaymentGateway, nem AWS/HTTP.
 *
 * Não altera nada em Order (nenhum write) — só lê o pedido para decidir a elegibilidade e derivar o valor a
 * cobrar. A confirmação do pedido quando o pagamento chega a PAID é responsabilidade de outra camada.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class CreatePaymentUseCase {

    private static final String COUNTER_ORDER_MESSAGE = "Este pedido é pago no balcão e não aceita pagamento online.";
    private static final String NOT_WAITING_MESSAGE = "Este pedido não está mais aguardando pagamento.";
    private static final String REFUNDED_MESSAGE =
            "O pagamento deste pedido foi estornado. Procure o atendimento do restaurante.";
    private static final String CLOSING_PREVIOUS_MESSAGE =
            "Ainda estamos encerrando o PIX anterior. Aguarde alguns segundos e tente de novo.";

    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;
    private final PaymentMapper paymentMapper;
    private final PaymentReconciliationService reconciliationService;
    private final PaymentChargeCreator chargeCreator;

    public PaymentResponse execute(String orderCode) {
        Order order = orderRepository.findByOrderCode(orderCode)
                .orElseThrow(() -> new OrderNotFoundException(orderCode));

        if (order.getPaymentMode() != PaymentMode.ONLINE) {
            throw reject(orderCode, "COUNTER_ORDER", COUNTER_ORDER_MESSAGE);
        }

        List<Payment> attempts = attemptsOf(orderCode);
        PaymentResponse settled = respondIfSettled(attempts, orderCode);
        if (settled != null) {
            return settled;
        }
        if (order.getStatus() != OrderStatus.PENDING_PAYMENT) {
            throw reject(orderCode, "ORDER_NOT_WAITING_PAYMENT", NOT_WAITING_MESSAGE);
        }

        Payment active = firstActive(attempts);
        if (active != null) {
            if (active.isReservationUnresolved()) {
                log.info("Reserva sem cobrança identificada para o pedido {} — retomando sem abrir outra tentativa", orderCode);
                return paymentMapper.toResponse(chargeCreator.resume(active));
            }
            log.info("Pagamento ativo já existe para o pedido {} — reconciliando antes de decidir", orderCode);
            reconciliationService.reconcile(active);

            attempts = attemptsOf(orderCode);
            settled = respondIfSettled(attempts, orderCode);
            if (settled != null) {
                return settled;
            }
            active = firstActive(attempts);
            if (active != null) {
                if (active.isReservationUnresolved()) {
                    return paymentMapper.toResponse(chargeCreator.resume(active));
                }
                if (active.isPastDeadline(Instant.now())) {
                    // O prazo do cliente acabou, mas o provedor não confirmou o encerramento: a cobrança pode
                    // seguir pagável. Não se devolve a antiga (já vencida na tela), não se cria outra e nada é
                    // encerrado pelo relógio.
                    throw reject(orderCode, "PREVIOUS_CHARGE_BEING_CLOSED", CLOSING_PREVIOUS_MESSAGE);
                }
                return paymentMapper.toResponse(active);
            }
            // O provedor confirmou que a tentativa anterior terminou: o pedido segue aguardando pagamento.
        }

        rejectWhileAnAttemptStillHasOpenCharges(attempts, orderCode);
        return paymentMapper.toResponse(chargeCreator.createNew(order));
    }

    /**
     * Cobrança extra em aberto ou intervenção pendente numa tentativa anterior: antes de rejeitar, tenta
     * reconciliar uma vez; só segue se o provedor confirmou o encerramento e não há intervenção humana.
     */
    private void rejectWhileAnAttemptStillHasOpenCharges(List<Payment> attempts, String orderCode) {
        List<Payment> blocking = attempts.stream().filter(Payment::blocksNewAttempt).toList();
        if (blocking.isEmpty()) {
            return;
        }
        blocking.forEach(reconciliationService::reconcile);
        boolean stillBlocked = attemptsOf(orderCode).stream().anyMatch(Payment::blocksNewAttempt);
        if (stillBlocked) {
            throw reject(orderCode, "PREVIOUS_ATTEMPT_HAS_OPEN_CHARGE", PaymentChargeCreator.VERIFYING_MESSAGE);
        }
    }

    /** PAID devolve a tentativa paga; REFUNDED impede a cobrança; sem nenhum dos dois devolve null. */
    private PaymentResponse respondIfSettled(List<Payment> attempts, String orderCode) {
        Payment paid = firstWithStatus(attempts, PaymentStatus.PAID);
        if (paid != null) {
            log.info("Pedido {} já tem pagamento confirmado — devolvendo a tentativa {}", orderCode, paid.getPaymentId());
            return paymentMapper.toResponse(paid);
        }
        if (firstWithStatus(attempts, PaymentStatus.REFUNDED) != null) {
            throw reject(orderCode, "PAYMENT_REFUNDED", REFUNDED_MESSAGE);
        }
        return null;
    }

    private PaymentNotAllowedException reject(String orderCode, String reason, String message) {
        log.info("PAYMENT_NOT_ALLOWED orderCode={} reason={}", orderCode, reason);
        return new PaymentNotAllowedException(message);
    }

    private List<Payment> attemptsOf(String orderCode) {
        return paymentRepository.findByOrderCodeOrderByCreatedAtDesc(orderCode);
    }

    private static Payment firstActive(List<Payment> attempts) {
        return attempts.stream()
                .filter(Payment::isActive)
                .findFirst()
                .orElse(null);
    }

    private static Payment firstWithStatus(List<Payment> attempts, PaymentStatus status) {
        return attempts.stream()
                .filter(attempt -> attempt.getStatus() == status)
                .findFirst()
                .orElse(null);
    }
}
