package com.pedacinhodemaria.modules.payment.service;

import com.pedacinhodemaria.modules.order.service.ConfirmOrderPaymentUseCase;
import com.pedacinhodemaria.modules.payment.domain.ApplyEventResult;
import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.domain.PaymentEvent;
import com.pedacinhodemaria.modules.payment.domain.PaymentEventType;
import com.pedacinhodemaria.modules.payment.domain.PaymentStatus;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGateway;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayStatus;
import com.pedacinhodemaria.modules.payment.repository.PaymentRepository;
import com.pedacinhodemaria.modules.payment.repository.PaymentVersionGuard;
import com.pedacinhodemaria.shared.exception.PaymentConcurrencyException;
import com.pedacinhodemaria.shared.exception.PaymentNotFoundException;
import com.pedacinhodemaria.shared.exception.PaymentVerificationException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import java.util.Set;

/**
 * Aplica um evento vindo do gateway/provider a um Payment existente e, quando o Payment está PAID, libera
 * o pedido correspondente para a cozinha.
 *
 * CONFIANÇA: o corpo de um webhook não é assinado, então nenhum evento que muda o destino de uma cobrança
 * ativa é aplicado sem o provedor confirmá-lo. Aprovação exige mesma referência, valor, moeda e estado
 * aprovado; falha, expiração e cancelamento exigem referência igual e um estado final não aprovado.
 * Divergência ou estado ainda pendente vira PaymentVerificationException (409): a Consumer reentrega até
 * a DLQ. Assim uma informação não autoritativa nunca encerra a cobrança nem libera uma nova.
 *
 * CONFIRMAÇÃO DO PEDIDO: quando o Payment termina PAID, a confirmação do Order é pedida (idempotente, então
 * reentregas curam "PAID gravado, pedido ainda pendente"). Exceção: PAID marcado reviewRequired (aprovação
 * depois de FAILED/EXPIRED/CANCELLED) NÃO libera o pedido sozinho, porque a cobrança já tinha sido
 * encerrada; fica registrado para revisão humana.
 *
 * CONCORRÊNCIA — leia antes de alterar este arquivo:
 * Payment.apply(event) é puro em memória (lê o estado atual, decide, muta). "buscar → aplicar → salvar"
 * sofreria lost update. A persistência usa MongoTemplate.findAndReplace condicional: o documento só é
 * substituído se ainda tiver o MESMO status E o MESMO número de eventos registrados da leitura. O status
 * sozinho não basta: dois eventos diferentes (ex.: duas aprovações com ids distintos, ou um evento
 * ignorado e outro aplicado) mantêm o status e um sobrescreveria o outro. Como cada evento tratado é
 * acrescentado a `events` e a lista só cresce, o tamanho funciona como versão para eventos. Outros
 * escritores do mesmo documento (reserva atômica, cobranças extras, intervenção) não acrescentam eventos,
 * então o replace também confere `revision`, que todo escritor incrementa: sem isso um replace apagaria
 * o que essas escritas acabaram de gravar. Se outra escrita ganhou a corrida, o replace não casa (null) e
 * o método relê e retenta, no máximo MAX_ATTEMPTS vezes.
 *
 * POLÍTICA DE LIBERAÇÃO DO PEDIDO: o pedido é liberado quando a cobrança PRINCIPAL está PAID, confirmada pelo
 * provedor, e não está reviewRequired. Cobranças extras, intervenção (interventionReason) e revisão humana
 * pendente (needsHumanReview) só impedem abrir uma NOVA cobrança (Payment.blocksNewAttempt); nunca seguram
 * um pedido já pago. Uma cobrança extra aprovada com a principal não paga NÃO libera o pedido: exige decisão
 * humana (estorno ou liberação manual), porque só a cobrança principal passa pela verificação autoritativa.
 *
 * RESERVA AINDA NÃO CONCLUÍDA: um evento para um Payment em CREATED sem providerTransactionId não pode ser
 * confirmado junto ao provedor (não há o que consultar) nem aplicado. Vira PaymentVerificationException
 * (409) e a Consumer reentrega; quando a reserva concluir, o mesmo evento é aplicado normalmente.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ProcessPaymentEventUseCase {

    private static final int MAX_ATTEMPTS = 3;
    private static final String EXPECTED_CURRENCY = "BRL";
    private static final Set<PaymentEventType> DEAD_STATES =
            Set.of(PaymentEventType.PAYMENT_FAILED, PaymentEventType.PAYMENT_EXPIRED, PaymentEventType.PAYMENT_CANCELLED);

    private final PaymentRepository paymentRepository;
    private final MongoTemplate mongoTemplate;
    private final PaymentGateway paymentGateway;
    private final ConfirmOrderPaymentUseCase confirmOrderPaymentUseCase;

    public ApplyEventResult execute(String paymentId, PaymentEvent event) {
        Payment payment = findPayment(paymentId);
        rejectWhileReservationIsUnresolved(payment, event);
        if (requiresProviderConfirmation(payment, event)) {
            verifyWithProvider(payment, event.getType());
        }

        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            PaymentStatus statusBeforeApply = payment.getStatus();
            int eventsBeforeApply = payment.getEvents().size();
            long revisionBeforeApply = payment.getRevision();
            ApplyEventResult result = payment.apply(event);

            Query query = Query.query(new Criteria().andOperator(
                    Criteria.where("paymentId").is(paymentId)
                            .and("status").is(statusBeforeApply)
                            .and("events").size(eventsBeforeApply),
                    PaymentVersionGuard.revisionIs(revisionBeforeApply)));

            if (mongoTemplate.findAndReplace(query, payment) != null) {
                logResult(paymentId, event, result);
                confirmOrderWhenPaid(payment);
                return result;
            }

            log.debug("Corrida detectada ao processar evento {} do pagamento {} — tentativa {}/{}",
                    event.getProviderEventId(), paymentId, attempt, MAX_ATTEMPTS);
            if (attempt < MAX_ATTEMPTS) {
                payment = findPayment(paymentId);
            }
        }

        log.warn("Não foi possível processar o evento {} do pagamento {} após {} tentativas — corrida persistente",
                event.getProviderEventId(), paymentId, MAX_ATTEMPTS);
        throw new PaymentConcurrencyException(paymentId);
    }

    private void rejectWhileReservationIsUnresolved(Payment payment, PaymentEvent event) {
        if (payment.isReservationUnresolved()) {
            log.warn("PAYMENT_EVENT_BEFORE_RESERVATION_CONCLUDED paymentId={} eventType={} providerEventId={}",
                    payment.getPaymentId(), event.getType(), event.getProviderEventId());
            throw new PaymentVerificationException(payment.getPaymentId());
        }
    }

    private Payment findPayment(String paymentId) {
        return paymentRepository.findByPaymentId(paymentId).orElseThrow(() -> new PaymentNotFoundException(paymentId));
    }

    /** Aprovação sempre que o Payment ainda não está PAID; falha/expiração/cancelamento só em cobrança ativa. */
    private boolean requiresProviderConfirmation(Payment payment, PaymentEvent event) {
        return switch (event.getType()) {
            case PAYMENT_APPROVED -> payment.getStatus() != PaymentStatus.PAID;
            case PAYMENT_FAILED, PAYMENT_EXPIRED, PAYMENT_CANCELLED -> payment.isActive();
            case PROVIDER_ACCEPTED -> false;
        };
    }

    private void verifyWithProvider(Payment payment, PaymentEventType claimed) {
        PaymentGatewayStatus remote = paymentGateway.fetchPayment(payment.getProviderTransactionId());
        boolean confirmed = payment.getPaymentId().equals(remote.externalReference())
                && (claimed == PaymentEventType.PAYMENT_APPROVED
                        ? approvalMatches(payment, remote) : DEAD_STATES.contains(remote.state()));
        if (!confirmed) {
            log.warn("PAYMENT_VERIFICATION_FAILED paymentId={} claimed={} providerState={}",
                    payment.getPaymentId(), claimed, remote.state());
            throw new PaymentVerificationException(payment.getPaymentId());
        }
    }

    /**
     * A aprovação exige valor e moeda explícitos e iguais aos da reserva. Moeda ausente não prova BRL, e o
     * valor comparado sozinho não distingue moedas: sem essa evidência a verificação falha e o evento volta
     * para reprocessamento ou reconciliação.
     */
    private boolean approvalMatches(Payment payment, PaymentGatewayStatus remote) {
        return remote.state() == PaymentEventType.PAYMENT_APPROVED
                && remote.amount() != null
                && payment.getAmount().compareTo(remote.amount()) == 0
                && EXPECTED_CURRENCY.equals(remote.currency());
    }

    private void confirmOrderWhenPaid(Payment payment) {
        if (payment.getStatus() != PaymentStatus.PAID) {
            return;
        }
        if (payment.isReviewRequired()) {
            log.warn("PAYMENT_REVIEW_REQUIRED paymentId={} orderCode={} — pago após cobrança encerrada; pedido não liberado",
                    payment.getPaymentId(), payment.getOrderCode());
            return;
        }
        confirmOrderPaymentUseCase.execute(payment.getOrderCode());
    }

    private void logResult(String paymentId, PaymentEvent event, ApplyEventResult result) {
        if (result == ApplyEventResult.ANOMALY) {
            log.warn("Anomalia de pagamento: {} recebeu PAID após estado terminal — reviewRequired=true", paymentId);
        } else {
            log.info("Evento {} aplicado ao pagamento {} — resultado: {}", event.getProviderEventId(), paymentId, result);
        }
    }
}
