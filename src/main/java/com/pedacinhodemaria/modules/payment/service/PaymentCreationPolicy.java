package com.pedacinhodemaria.modules.payment.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;

/**
 * Política de criação da cobrança junto ao provedor: por quanto tempo uma execução detém a reserva e se, e
 * até quando, uma reserva já tentada pode ser repetida com a MESMA chave de idempotência.
 *
 * REPLAY DESLIGADO POR PADRÃO (replay-window = PT0S). Repetir a chave só evita uma segunda cobrança se o
 * provedor ainda a retém, e a retenção da chave para o PIX online (Orders API) não está comprovada. Se a
 * chave já tiver expirado, repetir a requisição CRIA outra order para a mesma referência e o cliente fica
 * com duas cobranças pagáveis. Sem garantia documentada, o comportamento seguro é chamar o provedor uma
 * única vez por reserva e deixar um resultado desconhecido em quarentena até haver evidência verificável
 * (ver ResolveAmbiguousReservationUseCase). Só ligue o replay com um prazo menor ou igual ao comprovado.
 *
 * O lease precisa superar com folga o pior caso da chamada HTTP (conexão 5 s + leitura 10 s, ver
 * RestClientTimeoutConfig); abaixo de MINIMUM_LEASE o contexto não sobe.
 */
@Component
public class PaymentCreationPolicy {

    static final Duration MINIMUM_LEASE = Duration.ofSeconds(20);

    private final Duration lease;
    private final Duration replayWindow;

    public PaymentCreationPolicy(@Value("${app.payment.creation.lease:PT45S}") Duration lease,
                                 @Value("${app.payment.creation.replay-window:PT0S}") Duration replayWindow) {
        if (lease == null || lease.compareTo(MINIMUM_LEASE) < 0) {
            throw new IllegalArgumentException(
                    "app.payment.creation.lease deve ser de no mínimo " + MINIMUM_LEASE + " (timeouts HTTP somam 15 s)");
        }
        if (replayWindow == null || replayWindow.isNegative()) {
            throw new IllegalArgumentException("app.payment.creation.replay-window não pode ser negativo");
        }
        this.lease = lease;
        this.replayWindow = replayWindow;
    }

    public Duration lease() {
        return lease;
    }

    public boolean replayEnabled() {
        return !replayWindow.isZero();
    }

    /** Menor instante de primeira tentativa que ainda permite repetir a chave; null com o replay desligado. */
    public Instant replayNotBefore(Instant now) {
        return replayEnabled() ? now.minus(replayWindow) : null;
    }
}
