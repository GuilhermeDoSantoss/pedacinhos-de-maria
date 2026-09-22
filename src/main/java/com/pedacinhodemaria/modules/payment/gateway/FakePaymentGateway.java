package com.pedacinhodemaria.modules.payment.gateway;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/**
 * Implementação sandbox — sem chamada externa nenhuma. É o ÚNICO bean de
 * PaymentGateway que existe no projeto nesta fase.
 *
 * DECISÃO DELIBERADA sobre profile: esta classe NÃO está restrita a
 * @Profile("dev"/"test"). Ela roda em TODOS os perfis, inclusive prod.
 *
 * Motivo: CreatePaymentUseCase depende de PaymentGateway por injeção de
 * construtor. Se este fosse o único bean e estivesse restrito a dev/test,
 * o contexto Spring falharia ao subir em produção (nenhum candidato para
 * o parâmetro do construtor) — isso derrubaria a inicialização de TODA a
 * aplicação em produção, não só do módulo Payment, violando a regra de
 * compatibilidade ("tudo que já funciona deve continuar funcionando").
 *
 * A mitigação correta não é restringir o profile — é deixar MUITO visível,
 * a cada boot, que nenhum pagamento real está sendo processado enquanto
 * este for o único gateway. O log abaixo roda em WARN em todo startup.
 *
 * BLOQUEADOR EXPLÍCITO: antes de uma fase que introduza um adapter real de
 * provider PIX, esta classe deve deixar de ser o único bean de
 * PaymentGateway ativo em produção — ou por perfil, ou por uma property de
 * feature flag explícita. Não fazer isso significa que "pagamentos" em
 * produção continuariam sendo sandbox silenciosamente.
 */
@Component
@Slf4j
public class FakePaymentGateway implements PaymentGateway {

    private static final int EXPIRATION_MINUTES = 30;

    @PostConstruct
    void warnAboutSandboxUsage() {
        log.warn("PAYMENT_GATEWAY_SANDBOX_ACTIVE — nenhum pagamento real está sendo processado; "
                + "FakePaymentGateway é o único PaymentGateway ativo neste ambiente. "
                + "Isto é esperado até a fase que introduzir o adapter real do provider PIX.");
    }

    @Override
    public PaymentGatewayResponse createPayment(PaymentGatewayRequest request) {
        String fakeTransactionId = "FAKE-" + UUID.randomUUID();
        String fakeQrCode = "00020126FAKE-PIX-" + request.paymentId();
        Instant expiresAt = Instant.now().plus(EXPIRATION_MINUTES, ChronoUnit.MINUTES);
        return new PaymentGatewayResponse(fakeTransactionId, fakeQrCode, fakeQrCode, expiresAt);
    }
}
