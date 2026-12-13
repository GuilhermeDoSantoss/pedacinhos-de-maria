package com.pedacinhodemaria.modules.order.domain;

import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.PersistenceCreator;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Duration;
import java.time.Instant;

/**
 * Registro da notificação manual de "pedido pronto" por WhatsApp, um documento por pedido.
 *
 * Fica em coleção própria, e não dentro de Order, de propósito: a mudança de status do pedido
 * carrega o Order inteiro e o regrava com save() (substituição do documento). Um campo embutido
 * gravado nesse intervalo seria apagado por essa gravação. Em coleção própria, as duas operações
 * nunca se sobrescrevem. O _id é o orderCode, o que garante no banco um único registro por pedido.
 *
 * Só guarda dados de controle e diagnóstico: nunca telefone nem texto da mensagem.
 * Os campos mudam por operações atômicas do banco (ver ReadyNotificationStore); o objeto é imutável.
 *
 * claimId identifica a tentativa que reservou o envio: o desfecho só é gravado se a reserva ainda
 * for a mesma, para que uma tentativa antiga e lenta não sobrescreva uma mais nova.
 */
@Document(collection = ReadyNotification.COLLECTION)
public class ReadyNotification {

    public static final String COLLECTION = "ready_notifications";

    /**
     * Limites da limpeza automática destes registros (MongoIndexInitializer recusa valores menores): a menor
     * retenção de pedidos com que ela pode ser ligada e a menor folga somada a essa retenção. Com eles, nenhum
     * registro expira antes de MIN_ORDER_RETENTION_DAYS + MIN_RETENTION_EXTRA_DAYS dias da sua reserva.
     */
    public static final int MIN_ORDER_RETENTION_DAYS = 1;
    public static final int MIN_RETENTION_EXTRA_DAYS = 1;

    /**
     * Idade do pedido abaixo da qual nenhum registro pode ter sido apagado pela limpeza, seja qual for a
     * configuração atual ou passada. Sai do menor prazo aceito, e não do prazo configurado, para continuar valendo
     * depois de aumentar, reduzir, ligar ou desligar a limpeza. A folga mínima fica de margem para diferença de
     * relógio entre a aplicação e o banco. Se o mínimo aceito mudar, este limite muda junto.
     */
    public static final Duration FIRST_SEND_WINDOW = Duration.ofDays(MIN_ORDER_RETENTION_DAYS);

    /** O que fazer diante do registro existente. */
    public enum Eligibility {
        /** Pode enviar: nunca enviado, ou a tentativa anterior foi recusada pelo provedor. */
        ALLOWED,
        /** Há um envio em andamento (reserva recente). Nunca é liberado, nem com confirmação. */
        IN_PROGRESS,
        /** Pode ter havido envio anterior (aceito, não confirmado ou abandonado). Só com confirmação explícita. */
        CONFIRMATION_REQUIRED
    }

    @Id
    private final String orderCode;
    private final ReadyNotificationState state;
    private final String claimId;
    private final Instant claimedAt;
    private final Instant finishedAt;
    private final String providerMessageId;
    private final String failureCode;
    private final int attempts;
    private final String resendConfirmedBy;
    private final Instant resendConfirmedAt;

    // Acompanhamento da tentativa ATUAL pelo webhook da Meta. Só o evento cujo id de mensagem é igual a
    // providerMessageId atualiza estes campos; eventos de tentativas anteriores nunca chegam aqui.
    private final WhatsAppDeliveryStatus deliveryStatus;
    private final Integer deliveryRank;
    private final Instant deliveryEventAt;
    private final Instant deliveryUpdatedAt;
    private final String deliveryErrorCode;

    public ReadyNotification(String orderCode, ReadyNotificationState state, String claimId, Instant claimedAt,
                             Instant finishedAt, String providerMessageId, String failureCode, int attempts,
                             String resendConfirmedBy, Instant resendConfirmedAt) {
        this(orderCode, state, claimId, claimedAt, finishedAt, providerMessageId, failureCode, attempts,
                resendConfirmedBy, resendConfirmedAt, null, null, null, null, null);
    }

    @PersistenceCreator
    public ReadyNotification(String orderCode, ReadyNotificationState state, String claimId, Instant claimedAt,
                             Instant finishedAt, String providerMessageId, String failureCode, int attempts,
                             String resendConfirmedBy, Instant resendConfirmedAt,
                             WhatsAppDeliveryStatus deliveryStatus, Integer deliveryRank, Instant deliveryEventAt,
                             Instant deliveryUpdatedAt, String deliveryErrorCode) {
        this.deliveryStatus = deliveryStatus;
        this.deliveryRank = deliveryRank;
        this.deliveryEventAt = deliveryEventAt;
        this.deliveryUpdatedAt = deliveryUpdatedAt;
        this.deliveryErrorCode = deliveryErrorCode;
        this.orderCode = orderCode;
        this.state = state;
        this.claimId = claimId;
        this.claimedAt = claimedAt;
        this.finishedAt = finishedAt;
        this.providerMessageId = providerMessageId;
        this.failureCode = failureCode;
        this.attempts = attempts;
        this.resendConfirmedBy = resendConfirmedBy;
        this.resendConfirmedAt = resendConfirmedAt;
    }

    public String getOrderCode() { return orderCode; }
    public ReadyNotificationState getState() { return state; }
    public String getClaimId() { return claimId; }
    public Instant getClaimedAt() { return claimedAt; }
    public Instant getFinishedAt() { return finishedAt; }
    public String getProviderMessageId() { return providerMessageId; }
    public String getFailureCode() { return failureCode; }
    public int getAttempts() { return attempts; }
    public String getResendConfirmedBy() { return resendConfirmedBy; }
    public Instant getResendConfirmedAt() { return resendConfirmedAt; }
    public WhatsAppDeliveryStatus getDeliveryStatus() { return deliveryStatus; }
    public Integer getDeliveryRank() { return deliveryRank; }
    public Instant getDeliveryEventAt() { return deliveryEventAt; }
    public Instant getDeliveryUpdatedAt() { return deliveryUpdatedAt; }
    public String getDeliveryErrorCode() { return deliveryErrorCode; }

    /**
     * Política de reenvio. A reserva do banco (ReadyNotificationStore.claim) aplica a mesma regra
     * de forma atômica; este método permite recusar cedo, com a mensagem certa.
     *
     * Quando pode ter havido envio anterior (ACCEPTED, UNKNOWN ou SENDING abandonado), um novo envio
     * exige confirmação explícita de quem pediu: um simples intervalo de espera não garante que a
     * mensagem anterior não saiu. Só REJECTED (o provedor recusou) e a ausência de registro liberam.
     * SENDING dentro do prazo bloqueia sempre: há outra requisição em curso.
     */
    public static Eligibility eligibility(ReadyNotification notification, Instant now, Duration lease,
                                          boolean resendConfirmed) {
        if (notification == null || notification.state == null) {
            return Eligibility.ALLOWED;
        }
        return switch (notification.state) {
            case REJECTED -> Eligibility.ALLOWED;
            case ACCEPTED, UNKNOWN -> resendConfirmed ? Eligibility.ALLOWED : Eligibility.CONFIRMATION_REQUIRED;
            case SENDING -> {
                boolean fresh = notification.claimedAt != null && notification.claimedAt.plus(lease).isAfter(now);
                if (fresh) {
                    yield Eligibility.IN_PROGRESS;
                }
                yield resendConfirmed ? Eligibility.ALLOWED : Eligibility.CONFIRMATION_REQUIRED;
            }
        };
    }

    /**
     * Sem registro, o pedido só é um primeiro envio inequívoco quando a data de criação existe, não está no futuro
     * e ele é mais novo que FIRST_SEND_WINDOW. Fora disso a ausência do registro não prova que nada foi enviado
     * (o registro pode ter expirado), e o envio exige confirmação explícita. Vale com a limpeza ligada ou desligada:
     * desligar não devolve registros já apagados.
     */
    public static boolean isUnambiguousFirstSend(Instant orderCreatedAt, Instant now) {
        return orderCreatedAt != null && !orderCreatedAt.isAfter(now)
                && orderCreatedAt.plus(FIRST_SEND_WINDOW).isAfter(now);
    }

    /** true quando um novo envio estaria passando por cima de uma possível mensagem anterior. */
    public static boolean mayHavePreviousSend(ReadyNotification notification) {
        return notification != null && notification.state != null && notification.state != ReadyNotificationState.REJECTED;
    }
}
