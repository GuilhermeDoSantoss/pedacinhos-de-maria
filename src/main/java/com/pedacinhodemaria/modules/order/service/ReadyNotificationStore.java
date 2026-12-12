package com.pedacinhodemaria.modules.order.service;

import com.pedacinhodemaria.modules.order.domain.ReadyNotification;
import com.pedacinhodemaria.modules.order.domain.ReadyNotificationState;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * Persistência do registro de notificação de "pedido pronto". As operações de escrita são
 * atômicas e condicionais, para que requisições simultâneas não se atropelem.
 */
public interface ReadyNotificationStore {

    Optional<ReadyNotification> find(String orderCode);

    /**
     * Reserva a tentativa de envio. Só uma de várias chamadas simultâneas obtém a reserva.
     *
     * @param resendConfirmed true quando o chamador confirmou explicitamente que aceita repetir um
     *                        envio que pode já ter saído; só então ACCEPTED, UNKNOWN e SENDING
     *                        abandonado (mais antigo que o prazo) podem ser reservados de novo
     * @return true se esta chamada obteve a reserva
     */
    boolean claim(String orderCode, String claimId, Instant now, Duration lease,
                  boolean resendConfirmed, String confirmedBy);

    /**
     * Grava o desfecho da tentativa, somente se a reserva ainda for a de claimId e estiver em SENDING.
     *
     * @return true se o desfecho foi gravado
     */
    boolean finish(String orderCode, String claimId, ReadyNotificationState state,
                   String providerMessageId, String failureCode, Instant now);
}
