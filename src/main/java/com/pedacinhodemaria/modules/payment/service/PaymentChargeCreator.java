package com.pedacinhodemaria.modules.payment.service;

import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.domain.ProviderCharge;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGateway;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayInvalidResponseException;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayRequest;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayResponse;
import com.pedacinhodemaria.modules.payment.repository.PaymentReservationRepository;
import com.pedacinhodemaria.modules.payment.repository.PaymentReservationRepository.ClaimRequest;
import com.pedacinhodemaria.modules.payment.repository.PaymentReservationRepository.ReservationResult;
import com.pedacinhodemaria.shared.exception.PaymentNotAllowedException;
import com.pedacinhodemaria.shared.exception.PaymentNotFoundException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Cria a cobrança de uma tentativa de pagamento junto ao provedor, com a reserva persistida ANTES da
 * chamada externa.
 *
 * ORDEM: (1) reserva CREATED gravada, com paymentId e valor congelados; o índice único parcial por pedido
 * garante uma tentativa ativa; (2) posse atômica da reserva (claim) por esta execução; (3) chamada ao
 * provedor com a chave de idempotência = paymentId, sempre a mesma para esta reserva; (4) conclusão atômica
 * CREATED → PENDING, fenceada pelo token da posse.
 *
 * RESULTADO DESCONHECIDO: qualquer falha da chamada deixa a reserva em CREATED. Timeout, 5xx, 4xx ambíguo
 * ou resposta ilegível NÃO provam que nenhuma cobrança existe, então nada é encerrado e nenhuma nova
 * tentativa é aberta por causa disso, nem pelo passar do tempo, nem pela falta de providerTransactionId. O
 * provedor só é chamado de novo para a mesma reserva se a política de replay permitir (desligada por
 * padrão, ver PaymentCreationPolicy), sempre com a MESMA chave e o MESMO valor originais.
 *
 * EXECUÇÃO SUPERADA: a conclusão só vale para quem ainda tem a posse. Quem a perdeu e já tinha uma cobrança
 * no provedor não a descarta nem a sobrescreve: se for a mesma da principal, nada a fazer; se for outra, é
 * cobrança extra e vai para OrphanChargeNeutralizer.
 *
 * PRAZO: expiresAt conta de readyAt (quando a cobrança ficou pronta), não de createdAt (a reserva), e é o
 * menor entre a validade do provedor e 5 minutos. Não é a validade financeira da cobrança.
 *
 * COBRANÇA JÁ VENCIDA: se o provedor devolve a cobrança com vencimento anterior ou igual a readyAt, ela é
 * REGISTRADA (PENDING) e NÃO é entregue ao cliente; a reconciliação a cancela e confirma antes de qualquer
 * nova cobrança.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PaymentChargeCreator {

    /** Janela operacional mostrada ao cliente. Não é a validade financeira da cobrança no provedor. */
    static final Duration CUSTOMER_WINDOW = Duration.ofMinutes(5);

    static final String CONFIRMING_MESSAGE =
            "Estamos confirmando o seu PIX. Aguarde alguns instantes e consulte novamente.";
    static final String VERIFYING_MESSAGE =
            "Estamos verificando uma cobrança deste pedido. Procure o atendimento do restaurante se a situação persistir.";
    static final String ONLINE_UNAVAILABLE_MESSAGE =
            "O pagamento online está indisponível no momento. Procure o atendimento do restaurante.";
    static final String AMOUNT_NOT_CHARGEABLE_MESSAGE =
            "Não foi possível gerar o PIX deste pedido. Procure o atendimento do restaurante.";
    private static final String ALREADY_EXPIRED_MESSAGE =
            "Não foi possível gerar um PIX válido agora. Tente novamente em instantes.";

    private final PaymentReservationRepository reservations;
    private final PaymentGateway paymentGateway;
    private final OrphanChargeNeutralizer orphanChargeNeutralizer;
    private final PaymentCreationPolicy policy;
    private final Clock clock;
    private final OnlinePaymentAvailability onlineAvailability;

    /** Reserva uma nova tentativa para o pedido e a leva até a cobrança pronta. */
    public Payment createNew(Order order) {
        requireOnlinePaymentAvailable("createNew", order.getOrderCode());
        requireChargeableAmount(order.getTotalPrice(), order.getOrderCode());
        Instant now = clock.instant();
        Payment reservation = Payment.reserve(UUID.randomUUID().toString(), order.getOrderCode(),
                order.getTotalPrice(), paymentGateway.providerName(), now);
        ReservationResult result = reservations.reserve(reservation);
        if (!result.created()) {
            log.info("Reserva concorrente já existe para o pedido {} — seguindo com a tentativa {}",
                    order.getOrderCode(), result.payment().getPaymentId());
        }
        return resume(result.payment());
    }

    /**
     * Leva uma reserva já existente até a cobrança pronta. Uma tentativa que já tem cobrança identificada
     * (ou que já terminou) é devolvida como está.
     */
    public Payment resume(Payment payment) {
        if (!payment.isReservationUnresolved()) {
            return payment;
        }
        // Retomar uma reserva sem cobrança identificada chama o provedor para criar a cobrança, então exige a
        // mesma disponibilidade de uma criação nova. Consultas e reconciliações não passam por aqui.
        requireOnlinePaymentAvailable("resume", payment.getOrderCode());
        requireChargeableAmount(payment.getAmount(), payment.getOrderCode());
        Instant now = clock.instant();
        String token = UUID.randomUUID().toString();
        Optional<Payment> claimed = reservations.tryClaim(payment.getPaymentId(),
                new ClaimRequest(token, now, now.plus(policy.lease()), policy.replayNotBefore(now)));
        if (claimed.isEmpty()) {
            return notClaimed(payment);
        }
        Payment reserved = claimed.get();
        PaymentGatewayResponse response = callProvider(reserved, token);
        return conclude(reserved, token, response);
    }

    private void requireOnlinePaymentAvailable(String operation, String orderCode) {
        if (!onlineAvailability.isAvailable()) {
            log.error("PAYMENT_ONLINE_UNAVAILABLE operation={} orderCode={}", operation, orderCode);
            throw new PaymentNotAllowedException(ONLINE_UNAVAILABLE_MESSAGE);
        }
    }

    /**
     * O valor da reserva é o que será enviado ao provedor e depois conferido na confirmação. Um valor ausente,
     * não positivo ou com mais de duas casas decimais nunca vira reserva e nunca é enviado ao provedor, seja na
     * criação ou ao retomar uma reserva já gravada: ficaria sem como ser cobrado. A validação ocorre antes de a
     * reserva ser assumida, então uma reserva inválida permanece intacta e sem posse.
     */
    private void requireChargeableAmount(BigDecimal amount, String orderCode) {
        boolean chargeable = amount != null && amount.signum() > 0 && amount.stripTrailingZeros().scale() <= 2;
        if (!chargeable) {
            log.error("PAYMENT_AMOUNT_NOT_CHARGEABLE orderCode={}", orderCode);
            throw new PaymentNotAllowedException(AMOUNT_NOT_CHARGEABLE_MESSAGE);
        }
    }

    /**
     * Outra execução detém a reserva, ela já foi concluída/encerrada, ou o replay não é permitido. Só uma
     * cobrança já pronta e ativa é devolvida; nunca se chama o provedor sem a posse.
     */
    private Payment notClaimed(Payment payment) {
        Payment latest = reservations.findByPaymentId(payment.getPaymentId()).orElse(payment);
        if (!latest.isReservationUnresolved()) {
            if (latest.isActive()) {
                return latest;
            }
            throw new PaymentNotAllowedException(VERIFYING_MESSAGE);
        }
        log.warn("PAYMENT_RESERVATION_NOT_CLAIMABLE paymentId={} orderCode={}",
                latest.getPaymentId(), latest.getOrderCode());
        throw new PaymentNotAllowedException(CONFIRMING_MESSAGE);
    }

    private PaymentGatewayResponse callProvider(Payment reserved, String token) {
        try {
            // Valor e chave vêm da reserva, não do pedido: uma repetição nunca altera o que foi congelado.
            PaymentGatewayResponse response = paymentGateway.createPayment(
                    new PaymentGatewayRequest(reserved.getPaymentId(), reserved.getAmount()));
            if (response == null || response.providerTransactionId() == null || response.providerTransactionId().isBlank()) {
                throw new PaymentGatewayInvalidResponseException("Resposta do provedor sem identificador da cobrança");
            }
            return response;
        } catch (RuntimeException ex) {
            log.error("PAYMENT_CREATE_RESULT_UNKNOWN paymentId={} orderCode={} reason={}",
                    reserved.getPaymentId(), reserved.getOrderCode(), ex.getClass().getSimpleName());
            releaseQuietly(reserved.getPaymentId(), token);
            throw ex;
        }
    }

    private void releaseQuietly(String paymentId, String token) {
        try {
            reservations.releaseClaim(paymentId, token, clock.instant());
        } catch (RuntimeException ex) {
            log.warn("PAYMENT_CLAIM_RELEASE_FAILED paymentId={} reason={}", paymentId, ex.getClass().getSimpleName());
        }
    }

    private Payment conclude(Payment reserved, String token, PaymentGatewayResponse response) {
        Instant readyAt = clock.instant();
        Instant expiresAt = customerDeadline(response.expiresAt(), readyAt);
        ProviderCharge charge = new ProviderCharge(response.providerTransactionId(), response.qrCode(), response.copyPaste(),
                response.checkoutUrl());

        Optional<Payment> concluded = reservations.complete(reserved.getPaymentId(), token, charge, readyAt, expiresAt, readyAt);
        if (concluded.isEmpty()) {
            return resolveSupersededExecution(reserved.getPaymentId(), response.providerTransactionId());
        }

        Payment saved = concluded.get();
        log.info("Pagamento {} criado para o pedido {} — valor: {}", saved.getPaymentId(), saved.getOrderCode(), saved.getAmount());
        if (saved.isPastDeadline(readyAt)) {
            log.error("PAYMENT_CREATED_ALREADY_EXPIRED paymentId={} orderCode={} providerTransactionId={}",
                    saved.getPaymentId(), saved.getOrderCode(), saved.getProviderTransactionId());
            throw new PaymentGatewayInvalidResponseException(ALREADY_EXPIRED_MESSAGE);
        }
        return saved;
    }

    /**
     * Esta execução perdeu a posse (ou a reserva foi concluída/encerrada por outro caminho) depois de já ter
     * uma cobrança no provedor. Nada é sobrescrito e a cobrança nunca é descartada.
     */
    private Payment resolveSupersededExecution(String paymentId, String ownChargeId) {
        Payment current = reservations.findByPaymentId(paymentId).orElseThrow(() -> new PaymentNotFoundException(paymentId));
        if (ownChargeId.equals(current.getProviderTransactionId())) {
            return current;
        }
        log.error("PAYMENT_PROVIDER_CHARGE_SUPERSEDED paymentId={} chargeId={} currentStatus={}",
                paymentId, ownChargeId, current.getStatus());
        orphanChargeNeutralizer.registerAndNeutralize(paymentId, ownChargeId);

        Payment latest = reservations.findByPaymentId(paymentId).orElse(current);
        if (latest.isReservationUnresolved()) {
            throw new PaymentNotAllowedException(CONFIRMING_MESSAGE);
        }
        if (latest.isActive()) {
            return latest;
        }
        throw new PaymentNotAllowedException(VERIFYING_MESSAGE);
    }

    /**
     * Prazo mostrado ao cliente: 5 minutos a partir de quando a cobrança ficou pronta, ou a validade do
     * provedor, se ela terminar antes (a cobrança não pode valer além do que o provedor aceita).
     */
    static Instant customerDeadline(Instant providerExpiry, Instant readyAt) {
        Instant window = readyAt.plus(CUSTOMER_WINDOW);
        return providerExpiry == null || providerExpiry.isAfter(window) ? window : providerExpiry;
    }
}
