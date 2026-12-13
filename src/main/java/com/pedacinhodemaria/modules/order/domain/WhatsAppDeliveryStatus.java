package com.pedacinhodemaria.modules.order.domain;

import java.util.Locale;
import java.util.Optional;

/**
 * Situação da mensagem informada pela Meta por webhook, DEPOIS de a API aceitar o envio. É só acompanhamento: nunca
 * altera o pedido nem o estado de ReadyNotification.
 *
 * A ordem (rank) define quem vence quando os eventos chegam repetidos ou fora de ordem: um evento só é aplicado se
 * tiver rank maior que o já registrado, então "entregue" nunca volta para "enviado". FAILED fica acima de SENT
 * (uma falha confirmada vale mais que "enviado"), mas abaixo de DELIVERED e READ (um comprovante de entrega ou de
 * leitura vale mais que uma falha tardia ou fora de ordem).
 */
public enum WhatsAppDeliveryStatus {
    SENT(1),
    FAILED(2),
    DELIVERED(3),
    READ(4);

    private final int rank;

    WhatsAppDeliveryStatus(int rank) {
        this.rank = rank;
    }

    public int rank() {
        return rank;
    }

    /** true se este evento deve substituir o registrado (nenhum, ou de rank menor). */
    public boolean supersedes(Integer currentRank) {
        return currentRank == null || currentRank < rank;
    }

    /** Converte o campo status do webhook; desconhecidos (deleted, warning...) devolvem vazio e são ignorados. */
    public static Optional<WhatsAppDeliveryStatus> fromProvider(String value) {
        if (value == null) {
            return Optional.empty();
        }
        return switch (value.toLowerCase(Locale.ROOT)) {
            case "sent" -> Optional.of(SENT);
            case "delivered" -> Optional.of(DELIVERED);
            case "read" -> Optional.of(READ);
            case "failed" -> Optional.of(FAILED);
            default -> Optional.empty();
        };
    }
}
