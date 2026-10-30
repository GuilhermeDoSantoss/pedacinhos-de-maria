package com.pedacinhodemaria.modules.payment.service;

import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.domain.PaymentMethod;
import com.pedacinhodemaria.modules.order.domain.PaymentMode;
import com.pedacinhodemaria.modules.order.repository.OrderRepository;
import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.domain.PaymentStatus;
import com.pedacinhodemaria.modules.payment.dto.PaymentResponse;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGateway;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayInvalidResponseException;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayRequest;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayResponse;
import com.pedacinhodemaria.modules.payment.mapper.PaymentMapper;
import com.pedacinhodemaria.modules.payment.repository.PaymentRepository;
import com.pedacinhodemaria.shared.exception.OrderNotFoundException;
import com.pedacinhodemaria.shared.exception.PaymentNotAllowedException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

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
 * PRAZO: expiresAt é o prazo mostrado ao cliente e começa quando a cobrança está pronta: o menor entre a
 * validade informada pelo provedor e 5 minutos. Não é a validade da cobrança no provedor, que pode ser muito
 * maior, e passar dele não encerra nada: a tentativa só termina quando o provedor confirma (ver
 * PaymentReconciliationService). Aprovação confirmada depois do prazo continua sendo reconhecida.
 *
 * COBRANÇA JÁ VENCIDA: se o provedor aceitar a cobrança mas devolvê-la com vencimento anterior ou igual ao
 * instante em que ficou pronta, ela é REGISTRADA e NÃO é entregue ao cliente. A ordem existe no provedor e
 * pode ser paga: abandoná-la sem registro, ou repetir o pedido com outra chave, deixaria uma cobrança sem dono.
 * Como qualquer tentativa ativa vencida, ela é encerrada pela reconciliação (cancelar e confirmar) antes de
 * qualquer nova cobrança.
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

    /** Janela operacional mostrada ao cliente. Não é a validade financeira da cobrança no provedor. */
    private static final Duration CUSTOMER_WINDOW = Duration.ofMinutes(5);

    private static final String COUNTER_ORDER_MESSAGE = "Este pedido é pago no balcão e não aceita pagamento online.";
    private static final String NOT_WAITING_MESSAGE = "Este pedido não está mais aguardando pagamento.";
    private static final String REFUNDED_MESSAGE =
            "O pagamento deste pedido foi estornado. Procure o atendimento do restaurante.";
    private static final String CLOSING_PREVIOUS_MESSAGE =
            "Ainda estamos encerrando o PIX anterior. Aguarde alguns segundos e tente de novo.";
    private static final String ALREADY_EXPIRED_MESSAGE =
            "Não foi possível gerar um PIX válido agora. Tente novamente em instantes.";

    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;
    private final PaymentGateway paymentGateway;
    private final PaymentMapper paymentMapper;
    private final PaymentReconciliationService reconciliationService;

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
            log.info("Pagamento ativo já existe para o pedido {} — reconciliando antes de decidir", orderCode);
            reconciliationService.reconcile(active);

            attempts = attemptsOf(orderCode);
            settled = respondIfSettled(attempts, orderCode);
            if (settled != null) {
                return settled;
            }
            active = firstActive(attempts);
            if (active != null) {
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

        return createNewAttempt(order, orderCode);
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

    private PaymentResponse createNewAttempt(Order order, String orderCode) {
        String paymentId = UUID.randomUUID().toString();
        PaymentGatewayResponse gatewayResponse = paymentGateway.createPayment(
                new PaymentGatewayRequest(paymentId, order.getTotalPrice()));

        // A cobrança está pronta agora: é daqui que o cliente conta os 5 minutos (createdAt e o prazo partem
        // do mesmo instante, então a tela vê exatamente a janela).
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
                .expiresAt(customerDeadline(gatewayResponse.expiresAt(), now))
                .createdAt(now)
                .updatedAt(now)
                .build();

        Payment saved = persistNewAttempt(payment, orderCode);
        log.info("Pagamento {} criado para o pedido {} — valor: {}", saved.getPaymentId(), orderCode, saved.getAmount());

        if (paymentId.equals(saved.getPaymentId()) && saved.isPastDeadline(now)) {
            // A cobrança existe no provedor e já está registrada (a reconciliação a cancelará e confirmará),
            // mas o cliente não recebe um PIX que nasceu vencido. Nenhuma outra cobrança é aberta aqui.
            log.error("PAYMENT_CREATED_ALREADY_EXPIRED paymentId={} orderCode={} providerTransactionId={}",
                    saved.getPaymentId(), orderCode, saved.getProviderTransactionId());
            throw new PaymentGatewayInvalidResponseException(ALREADY_EXPIRED_MESSAGE);
        }

        return paymentMapper.toResponse(saved);
    }

    /**
     * Prazo mostrado ao cliente: 5 minutos a partir de quando a cobrança ficou pronta, ou a validade do
     * provedor, se ela terminar antes (a cobrança não pode valer além do que o provedor aceita).
     */
    static Instant customerDeadline(Instant providerExpiry, Instant readyAt) {
        Instant window = readyAt.plus(CUSTOMER_WINDOW);
        return providerExpiry == null || providerExpiry.isAfter(window) ? window : providerExpiry;
    }

    private List<Payment> attemptsOf(String orderCode) {
        return paymentRepository.findByOrderCodeOrderByCreatedAtDesc(orderCode);
    }

    private Payment findActivePayment(String orderCode) {
        return firstActive(attemptsOf(orderCode));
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

    /**
     * O índice único parcial (order_code_active_unique, ver
     * MongoIndexInitializer) é a garantia real contra duas criações
     * concorrentes — a checagem acima (firstActive) fecha a janela na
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
