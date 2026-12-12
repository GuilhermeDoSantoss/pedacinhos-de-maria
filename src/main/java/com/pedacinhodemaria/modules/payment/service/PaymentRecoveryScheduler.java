package com.pedacinhodemaria.modules.payment.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Dispara a recuperação periodicamente (o @EnableScheduling já existe em PedacinhoApplication).
 *
 * FAIL-CLOSED: DESLIGADO por padrão. O bean só existe com app.payment.recovery.enabled=true, explicitamente; com a
 * propriedade ausente, vazia ou false, nada é consultado no provedor nem atualizado no banco ao iniciar o backend.
 * Também fica desligado no perfil de manutenção p4-ops. Nunca lança.
 *
 * Em várias instâncias, cada uma roda o ciclo: é seguro porque tudo que ele aciona é idempotente e verificado no provedor.
 */
@Component
@Profile("!p4-ops")
@ConditionalOnProperty(name = "app.payment.recovery.enabled", havingValue = "true", matchIfMissing = false)
@Slf4j
public class PaymentRecoveryScheduler {

    static final int MAX_BATCH = 200;

    private final PaymentRecoveryService recoveryService;
    private final Duration pendingLookback;
    private final Duration paidLookback;
    private final int batchSize;

    public PaymentRecoveryScheduler(PaymentRecoveryService recoveryService,
                                    @Value("${app.payment.recovery.pending-lookback:PT72H}") Duration pendingLookback,
                                    @Value("${app.payment.recovery.paid-lookback:PT2H}") Duration paidLookback,
                                    @Value("${app.payment.recovery.batch-size:50}") int batchSize) {
        if (pendingLookback.isNegative() || pendingLookback.isZero() || paidLookback.isNegative() || paidLookback.isZero()) {
            throw new IllegalArgumentException("app.payment.recovery.*-lookback devem ser positivos");
        }
        if (batchSize < 1 || batchSize > MAX_BATCH) {
            throw new IllegalArgumentException("app.payment.recovery.batch-size deve estar entre 1 e " + MAX_BATCH);
        }
        this.recoveryService = recoveryService;
        this.pendingLookback = pendingLookback;
        this.paidLookback = paidLookback;
        this.batchSize = batchSize;
    }

    @Scheduled(initialDelayString = "${app.payment.recovery.initial-delay:PT30S}",
            fixedDelayString = "${app.payment.recovery.interval:PT60S}")
    public void run() {
        try {
            recoveryService.recover(pendingLookback, paidLookback, batchSize);
        } catch (RuntimeException ex) {
            log.warn("PAYMENT_RECOVERY_CYCLE_FAILED reason={}", ex.getClass().getSimpleName());
        }
    }
}
