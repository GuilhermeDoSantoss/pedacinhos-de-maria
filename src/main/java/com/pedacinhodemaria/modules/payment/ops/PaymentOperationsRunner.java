package com.pedacinhodemaria.modules.payment.ops;

import com.pedacinhodemaria.modules.payment.domain.OrphanCharge;
import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.repository.PaymentReservationRepository;
import com.pedacinhodemaria.modules.payment.service.ResolveAmbiguousReservationUseCase;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Ponto de entrada OPERACIONAL para tentativas de pagamento em quarentena. Só existe com o perfil p4-ops, executa
 * UMA ação e encerra a aplicação; nunca é carregado em execução normal nem em testes.
 *
 *   --p4.action=inspect      --p4.paymentId=...                          somente leitura
 *   --p4.action=adopt        --p4.paymentId=... --p4.chargeId=...        o provedor precisa confirmar a cobrança
 *   --p4.action=close        --p4.paymentId=... --p4.evidence=...        verificação humana: nenhuma cobrança existe
 *   --p4.action=acknowledge  --p4.paymentId=... --p4.evidence=...        revisão humana concluída
 *
 * As três ações que ESCREVEM exigem ainda --p4.confirm=ESCREVER (evita execução acidental). O perfil p4-ops
 * desliga MongoIndexInitializer e LoginWarmupRunner, para que a manutenção não dispare collMod nem warm-up.
 * Códigos de saída: 0 ok, 1 recusado/falha, 2 uso inválido. Não chama o provedor para criar nada; só a adoção
 * consulta o provedor (leitura). Não imprime QR, copia-e-cola nem segredos.
 */
@Component
@Profile("p4-ops")
@RequiredArgsConstructor
@Slf4j
public class PaymentOperationsRunner implements ApplicationRunner {

    private static final String CONFIRMATION = "ESCREVER";
    private static final Set<String> WRITING_ACTIONS = Set.of("adopt", "close", "acknowledge");

    private final PaymentReservationRepository reservations;
    private final ResolveAmbiguousReservationUseCase resolver;
    private final ConfigurableApplicationContext context;

    @Override
    public void run(ApplicationArguments args) {
        int code = execute(option(args, "p4.action"), option(args, "p4.paymentId"),
                option(args, "p4.chargeId"), option(args, "p4.evidence"), option(args, "p4.confirm"));
        System.exit(SpringApplication.exit(context, () -> code));
    }

    int execute(String action, String paymentId, String chargeId, String evidence, String confirm) {
        if (isBlank(action) || isBlank(paymentId)) {
            log.error("P4_OPS uso: --p4.action=inspect|adopt|close|acknowledge --p4.paymentId=...");
            return 2;
        }
        if (WRITING_ACTIONS.contains(action) && !CONFIRMATION.equals(confirm)) {
            log.error("P4_OPS a ação {} escreve no banco: exige --p4.confirm={}", action, CONFIRMATION);
            return 2;
        }
        try {
            switch (action) {
                case "inspect" -> {
                    Payment payment = reservations.findByPaymentId(paymentId).orElse(null);
                    if (payment == null) {
                        log.error("P4_OPS pagamento não encontrado");
                        return 1;
                    }
                    describe(payment).forEach(line -> log.info("P4_OPS {}", line));
                }
                case "adopt" -> {
                    if (isBlank(chargeId)) {
                        log.error("P4_OPS adopt exige --p4.chargeId");
                        return 2;
                    }
                    describe(resolver.adoptProviderCharge(paymentId, chargeId)).forEach(line -> log.info("P4_OPS {}", line));
                }
                case "close" -> {
                    if (isBlank(evidence)) {
                        log.error("P4_OPS close exige --p4.evidence");
                        return 2;
                    }
                    describe(resolver.confirmNoChargeExists(paymentId, evidence)).forEach(line -> log.info("P4_OPS {}", line));
                }
                case "acknowledge" -> {
                    if (isBlank(evidence)) {
                        log.error("P4_OPS acknowledge exige --p4.evidence");
                        return 2;
                    }
                    describe(resolver.acknowledgeReview(paymentId, evidence)).forEach(line -> log.info("P4_OPS {}", line));
                }
                default -> {
                    log.error("P4_OPS ação desconhecida");
                    return 2;
                }
            }
            return 0;
        } catch (RuntimeException ex) {
            log.error("P4_OPS ação recusada ou falhou: {} — {}", ex.getClass().getSimpleName(), ex.getMessage());
            return 1;
        }
    }

    /** Resumo para decisão humana. Nunca inclui QR, copia-e-cola nem eventos completos. */
    static List<String> describe(Payment payment) {
        String orphans = payment.getOrphanCharges() == null ? "" : payment.getOrphanCharges().stream()
                .map((OrphanCharge o) -> o.getProviderTransactionId() + "=" + o.getLastKnownState())
                .collect(Collectors.joining(", "));
        return List.of(
                "paymentId=" + payment.getPaymentId() + " orderCode=" + payment.getOrderCode(),
                "status=" + payment.getStatus() + " provider=" + payment.getProvider() + " amount=" + payment.getAmount(),
                "providerTransactionId=" + payment.getProviderTransactionId(),
                "createdAt=" + payment.getCreatedAt() + " readyAt=" + payment.getReadyAt() + " expiresAt=" + payment.getExpiresAt(),
                "creationAttempts=" + payment.getCreationAttempts() + " firstAttemptAt=" + payment.getFirstCreationAttemptAt()
                        + " claimHeld=" + (payment.getCreationClaimToken() != null) + " claimUntil=" + payment.getCreationClaimUntil(),
                "executionUnaccounted=" + payment.isExecutionUnaccounted() + " needsHumanReview=" + payment.needsHumanReview()
                        + " humanReviewedAt=" + payment.getHumanReviewedAt(),
                "interventionReason=" + payment.getInterventionReason() + " blocksNewAttempt=" + payment.blocksNewAttempt(),
                "orphanCharges=[" + orphans + "] events=" + (payment.getEvents() == null ? 0 : payment.getEvents().size()));
    }

    private static String option(ApplicationArguments args, String name) {
        List<String> values = args.getOptionValues(name);
        return values == null || values.isEmpty() ? null : values.get(0);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
