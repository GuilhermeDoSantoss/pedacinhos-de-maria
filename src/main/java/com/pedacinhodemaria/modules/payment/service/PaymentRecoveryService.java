package com.pedacinhodemaria.modules.payment.service;

import com.pedacinhodemaria.modules.order.service.ConfirmOrderPaymentUseCase;
import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.repository.PaymentRecoveryRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * Recuperação independente do aplicativo do cliente: uma cobrança paga não pode depender de alguém abrir a tela
 * nem de o webhook chegar. NÃO decide nada sozinha; só aciona os caminhos que já existem e já verificam no provedor:
 *
 * 1. cobranças PENDING: PaymentReconciliationService.reconcile (consulta o provedor; aprovada vira PAID pelo mesmo
 *    pipeline do webhook, com ids de evento que se deduplicam; vencida a janela, cancela e só encerra se o provedor
 *    confirmar). Nunca cria cobrança e nunca confirma sem a verificação do provedor;
 * 2. cobranças PAID recentes sem revisão pendente: pede a confirmação do pedido, que é atômica e idempotente
 *    (cura "PAID gravado, pedido ainda pendente", ex.: queda entre as duas escritas).
 *
 * Falha em um item nunca interrompe os demais. Reservas ambíguas (CREATED) não entram aqui: seguem em quarentena.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PaymentRecoveryService {

    public record Report(int pendingChecked, int pendingFailed, int paidChecked, int paidFailed) {
    }

    private final PaymentRecoveryRepository repository;
    private final PaymentReconciliationService reconciliationService;
    private final ConfirmOrderPaymentUseCase confirmOrderPaymentUseCase;
    private final Clock clock;

    public Report recover(Duration pendingLookback, Duration paidLookback, int batchSize) {
        Instant now = clock.instant();
        int pendingChecked = 0;
        int pendingFailed = 0;
        for (Payment payment : repository.findPendingForRecovery(now.minus(pendingLookback), batchSize)) {
            pendingChecked++;
            try {
                reconciliationService.reconcile(payment);
            } catch (RuntimeException ex) {
                pendingFailed++;
                log.warn("PAYMENT_RECOVERY_PENDING_FAILED paymentId={} reason={}", payment.getPaymentId(), ex.getClass().getSimpleName());
            }
        }
        int paidChecked = 0;
        int paidFailed = 0;
        for (Payment payment : repository.findPaidForOrderHealing(now.minus(paidLookback), batchSize)) {
            paidChecked++;
            try {
                if (confirmOrderPaymentUseCase.execute(payment.getOrderCode())) {
                    log.warn("PAYMENT_RECOVERY_ORDER_HEALED paymentId={} orderCode={}", payment.getPaymentId(), payment.getOrderCode());
                }
            } catch (RuntimeException ex) {
                paidFailed++;
                log.warn("PAYMENT_RECOVERY_PAID_FAILED paymentId={} reason={}", payment.getPaymentId(), ex.getClass().getSimpleName());
            }
        }
        if (pendingChecked + paidChecked > 0) {
            log.info("PAYMENT_RECOVERY_CYCLE pending={}/{} falhas paid={}/{} falhas", pendingChecked, pendingFailed, paidChecked, paidFailed);
        }
        return new Report(pendingChecked, pendingFailed, paidChecked, paidFailed);
    }
}
