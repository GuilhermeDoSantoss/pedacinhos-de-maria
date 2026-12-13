package com.pedacinhodemaria.modules.order.service;

import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.domain.ReadyNotification;
import com.pedacinhodemaria.modules.order.domain.ReadyNotificationState;
import com.pedacinhodemaria.modules.order.domain.WhatsAppConsent;
import com.pedacinhodemaria.modules.order.dto.PublicOrderResponse;
import com.pedacinhodemaria.modules.order.repository.OrderRepository;
import com.pedacinhodemaria.shared.exception.OrderNotFoundException;
import com.pedacinhodemaria.shared.exception.OrderNotReadyForNotificationException;
import com.pedacinhodemaria.shared.exception.PhoneNumberNotAvailableException;
import com.pedacinhodemaria.shared.exception.ReadyNotificationConfirmationRequiredException;
import com.pedacinhodemaria.shared.exception.ReadyNotificationConflictException;
import com.pedacinhodemaria.shared.exception.ReadyNotificationNotRecordedException;
import com.pedacinhodemaria.shared.exception.WhatsAppConsentRequiredException;
import com.pedacinhodemaria.shared.exception.WhatsAppConsentRevokedException;
import com.pedacinhodemaria.shared.exception.WhatsAppDisabledException;
import com.pedacinhodemaria.shared.exception.WhatsAppMessageRejectedException;
import com.pedacinhodemaria.shared.exception.WhatsAppResultUnknownException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static com.pedacinhodemaria.modules.order.service.WhatsAppLogFields.errorType;
import static com.pedacinhodemaria.modules.order.service.WhatsAppLogFields.order;
import static com.pedacinhodemaria.modules.order.service.WhatsAppLogFields.safe;

/**
 * Envia manualmente, via WhatsApp, o aviso de "pedido pronto" (clique no telefone do cliente no
 * Dashboard). É independente do evento ORDER_STATUS_CHANGED do STOMP: um atualiza a tela do
 * cliente, o outro é uma mensagem direta ao celular.
 *
 * Regras, nesta ordem: o pedido existe; tem telefone utilizável; está em READY (o envio não
 * contorna a máquina de estados); o cliente autorizou o aviso com evidência íntegra (pedido para viagem, origem e
 * versão do texto conhecidas) e o número não foi revogado (sem isso nada é enviado, seja qual for a tela que
 * pediu); o registro de notificação permite enviar. Só então reserva a tentativa de forma atômica, confere de novo
 * que o pedido segue em READY e que o número segue sem revogação, e chama o provedor.
 *
 * Limite da revogação: a última leitura da lista de revogados acontece imediatamente antes da chamada HTTP. Uma
 * revogação gravada depois dela, durante a chamada ao provedor, não pode desfazer aquele envio (MongoDB e o provedor
 * não compartilham transação); ela vale para todo envio seguinte, inclusive reenvio confirmado.
 *
 * Reenvio: nunca é automático. Depois de REJECTED (o provedor recusou) pode-se tentar de novo. Se
 * pode ter havido envio anterior (ACCEPTED, resultado não confirmado ou tentativa abandonada),
 * repetir exige confirmação explícita (confirmResend), com quem pediu registrado no próprio registro
 * e no log. Um envio em andamento nunca é liberado.
 *
 * Persistência: o estado fica em coleção própria (ver ReadyNotification), então a mudança de status
 * do pedido não apaga o registro nem o contrário. Se o provedor aceitar a mensagem e o registro
 * falhar, o erro é reportado (ReadyNotificationNotRecordedException) em vez de um sucesso que
 * esconda a inconsistência; o registro continua "em envio" e bloqueia novos envios.
 *
 * Logs: só campos seguros (ver WhatsAppLogFields): código do pedido mascarado, referência opaca do id da mensagem
 * (mref, a mesma que o webhook registra quando usa o mesmo app secret), etapa, estado do envio e tipo do erro. Nunca
 * telefone, chave de revogação, id da mensagem, código completo ou a exceção. As exceções continuam sendo relançadas
 * como antes.
 *
 * A mensagem é o template de utilidade aprovado na Meta (o restaurante inicia a conversa); o envio só ocorre
 * com app.whatsapp.enabled=true, e o use case recusa antes de tocar no banco quando está desligado.
 * Aceito pela API não significa entregue nem lido.
 */
@Service
public class SendOrderReadyWhatsAppMessageUseCase {

    private static final Logger log = LoggerFactory.getLogger(SendOrderReadyWhatsAppMessageUseCase.class);

    /**
     * Prazo de uma reserva em envio. Deve ser maior que o tempo máximo da chamada ao provedor
     * (conexão + resposta, padrão 15 s); depois dele, a tentativa é tratada como abandonada.
     */
    static final Duration SENDING_LEASE = Duration.ofSeconds(60);

    private static final int RECORD_OUTCOME_ATTEMPTS = 2;

    private final OrderRepository orderRepository;
    private final ReadyNotificationStore notificationStore;
    private final WhatsAppOptOutStore optOutStore;
    private final WhatsAppMessageSender whatsAppMessageSender;
    private final PhoneNumberNormalizer phoneNumberNormalizer;
    private final Clock clock;
    private final WhatsAppLogFields logFields;

    /** Sem app secret: os logs não correlacionam mensagens (mref=unavailable). */
    public SendOrderReadyWhatsAppMessageUseCase(OrderRepository orderRepository,
                                                ReadyNotificationStore notificationStore,
                                                WhatsAppOptOutStore optOutStore,
                                                WhatsAppMessageSender whatsAppMessageSender,
                                                PhoneNumberNormalizer phoneNumberNormalizer,
                                                Clock clock) {
        this(orderRepository, notificationStore, optOutStore, whatsAppMessageSender, phoneNumberNormalizer, clock, null);
    }

    /** @param appSecret o mesmo app secret do webhook, para que envio e webhook registrem a mesma mref */
    @Autowired
    public SendOrderReadyWhatsAppMessageUseCase(OrderRepository orderRepository,
                                                ReadyNotificationStore notificationStore,
                                                WhatsAppOptOutStore optOutStore,
                                                WhatsAppMessageSender whatsAppMessageSender,
                                                PhoneNumberNormalizer phoneNumberNormalizer,
                                                Clock clock,
                                                @Value("${app.whatsapp.app-secret:}") String appSecret) {
        this.orderRepository = orderRepository;
        this.notificationStore = notificationStore;
        this.optOutStore = optOutStore;
        this.whatsAppMessageSender = whatsAppMessageSender;
        this.phoneNumberNormalizer = phoneNumberNormalizer;
        this.clock = clock;
        this.logFields = WhatsAppLogFields.fromAppSecret(appSecret);
    }

    /**
     * @param confirmResend confirmação explícita de quem pediu para repetir um envio que pode já ter saído
     * @param requestedBy   identificação de quem pediu (usuário autenticado), para rastreabilidade
     */
    public void execute(String orderCode, boolean confirmResend, String requestedBy) {
        if (!whatsAppMessageSender.isEnabled()) {
            throw new WhatsAppDisabledException();
        }

        Order order = orderRepository.findByOrderCode(orderCode)
                .orElseThrow(() -> new OrderNotFoundException(orderCode));

        String phoneNumber = usablePhoneNumber(order, orderCode);

        if (order.getStatus() != OrderStatus.READY) {
            log.info("WHATSAPP_READY_REFUSED order={} reason=STATUS_{}", order(orderCode), order.getStatus());
            throw new OrderNotReadyForNotificationException(orderCode);
        }

        WhatsAppConsent consent = order.getWhatsappConsent();
        if (consent == null) {
            log.info("WHATSAPP_READY_REFUSED order={} reason=NO_CONSENT", order(orderCode));
            throw new WhatsAppConsentRequiredException(orderCode);
        }
        if (!consent.isValidEvidenceFor(order.getOrderType())) {
            log.warn("WHATSAPP_READY_REFUSED order={} reason=CONSENT_EVIDENCE_INVALID", order(orderCode));
            throw new WhatsAppConsentRequiredException(orderCode);
        }
        String optOutKey = WhatsAppPhoneKey.fromNational(phoneNumber);
        if (optOutKey == null || optOutStore.isOptedOut(optOutKey)) {
            log.info("WHATSAPP_READY_REFUSED order={} reason=CONSENT_REVOKED", order(orderCode));
            throw new WhatsAppConsentRevokedException(orderCode);
        }

        Instant now = clock.instant();
        ReadyNotification existing = notificationStore.find(orderCode).orElse(null);
        switch (ReadyNotification.eligibility(existing, now, SENDING_LEASE, confirmResend)) {
            case IN_PROGRESS -> {
                log.info("WHATSAPP_READY_REFUSED order={} reason=IN_PROGRESS", order(orderCode));
                throw new ReadyNotificationConflictException(orderCode);
            }
            case CONFIRMATION_REQUIRED -> {
                log.warn("WHATSAPP_READY_REFUSED order={} reason=CONFIRMATION_REQUIRED previousState={} previousFailureCode={}",
                        order(orderCode), existing.getState(), code(existing.getFailureCode()));
                throw new ReadyNotificationConfirmationRequiredException(orderCode);
            }
            case ALLOWED -> { /* segue */ }
        }

        // A ausência do registro não prova que nada foi enviado: ele pode ter expirado pela limpeza automática
        // (hoje ou no passado) enquanto o pedido continuou no banco. Só o pedido comprovadamente recente segue
        // como primeiro envio; os demais exigem a mesma confirmação explícita de um reenvio.
        boolean recordMayHaveExpired = existing == null
                && !ReadyNotification.isUnambiguousFirstSend(order.getCreatedAt(), now);
        if (recordMayHaveExpired && !confirmResend) {
            log.warn("WHATSAPP_READY_REFUSED order={} reason=CONFIRMATION_REQUIRED previousState=RECORD_MAY_HAVE_EXPIRED",
                    order(orderCode));
            throw new ReadyNotificationConfirmationRequiredException(orderCode);
        }

        boolean overridesPossiblePreviousSend = confirmResend
                && (ReadyNotification.mayHavePreviousSend(existing) || recordMayHaveExpired);
        String claimId = UUID.randomUUID().toString();
        if (!notificationStore.claim(orderCode, claimId, now, SENDING_LEASE, overridesPossiblePreviousSend, requestedBy)) {
            log.info("WHATSAPP_READY_REFUSED order={} reason=CLAIM_LOST", order(orderCode));
            throw new ReadyNotificationConflictException(orderCode);
        }
        if (recordMayHaveExpired) {
            log.warn("WHATSAPP_READY_RESEND_CONFIRMED order={} requestedBy={} previousState=RECORD_MAY_HAVE_EXPIRED",
                    order(orderCode), safe(requestedBy));
        } else if (overridesPossiblePreviousSend) {
            log.warn("WHATSAPP_READY_RESEND_CONFIRMED order={} requestedBy={} previousState={} previousFailureCode={} previousMref={}",
                    order(orderCode), safe(requestedBy), existing.getState(), code(existing.getFailureCode()),
                    logFields.messageRef(existing.getProviderMessageId()));
        }

        // Últimas conferências antes de chamar o provedor. Se uma delas não puder ser feita, nada foi enviado: a
        // reserva é encerrada como recusada (nova tentativa sem confirmação) em vez de ficar "em envio" e exigir
        // confirmação de reenvio por um envio que nunca aconteceu.
        OrderStatus current;
        try {
            current = orderRepository.findByOrderCode(orderCode).map(Order::getStatus).orElse(null);
        } catch (RuntimeException ex) {
            recordOutcome(orderCode, claimId, ReadyNotificationState.REJECTED, null, "ORDER_RECHECK_FAILED");
            log.error("WHATSAPP_READY_REFUSED order={} reason=ORDER_RECHECK_FAILED phase=RECHECK sendState=NOT_SENT errorType={}",
                    order(orderCode), errorType(ex));
            throw ex;
        }
        if (current != OrderStatus.READY) {
            recordOutcome(orderCode, claimId, ReadyNotificationState.REJECTED, null, "ORDER_NO_LONGER_READY");
            log.info("WHATSAPP_READY_REFUSED order={} reason=STATUS_CHANGED_AFTER_CLAIM current={}", order(orderCode), current);
            throw new OrderNotReadyForNotificationException(orderCode);
        }

        // Uma revogação pode ter chegado entre a primeira conferência e a reserva. Esta é a última leitura antes da
        // chamada HTTP; o que ainda pode acontecer depois dela (revogação durante a chamada) não é evitável aqui,
        // porque MongoDB e o provedor não participam da mesma transação.
        boolean revoked;
        try {
            revoked = optOutStore.isOptedOut(optOutKey);
        } catch (RuntimeException ex) {
            recordOutcome(orderCode, claimId, ReadyNotificationState.REJECTED, null, "OPT_OUT_CHECK_FAILED");
            log.error("WHATSAPP_READY_REFUSED order={} reason=OPT_OUT_CHECK_FAILED phase=RECHECK sendState=NOT_SENT errorType={}",
                    order(orderCode), errorType(ex));
            throw ex;
        }
        if (revoked) {
            recordOutcome(orderCode, claimId, ReadyNotificationState.REJECTED, null, "CONSENT_REVOKED");
            log.info("WHATSAPP_READY_REFUSED order={} reason=CONSENT_REVOKED_AFTER_CLAIM", order(orderCode));
            throw new WhatsAppConsentRevokedException(orderCode);
        }

        String providerMessageId;
        try {
            providerMessageId = whatsAppMessageSender.sendOrderReady(
                    phoneNumber, PublicOrderResponse.firstName(order.getCustomerName()), orderCode);
        } catch (WhatsAppMessageRejectedException ex) {
            recordOutcome(orderCode, claimId, ReadyNotificationState.REJECTED, null, ex.getProviderCode());
            throw ex;
        } catch (WhatsAppResultUnknownException ex) {
            recordOutcome(orderCode, claimId, ReadyNotificationState.UNKNOWN, null, ex.getReason());
            throw ex;
        } catch (RuntimeException ex) {
            recordOutcome(orderCode, claimId, ReadyNotificationState.UNKNOWN, null, "UNEXPECTED_ERROR");
            // a chamada pode ter chegado à Meta: o resultado é desconhecido, nunca "não enviado"
            log.error("WHATSAPP_READY_RESULT_UNKNOWN order={} reason=UNEXPECTED_ERROR phase=PROVIDER_CALL sendState=UNKNOWN "
                    + "errorType={}", order(orderCode), errorType(ex));
            throw ex;
        }

        if (!recordOutcome(orderCode, claimId, ReadyNotificationState.ACCEPTED, providerMessageId, null)) {
            // claimId localiza o registro no banco; mref casa com o log do webhook quando o status da mensagem chegar
            log.error("WHATSAPP_READY_ACCEPTED_BUT_NOT_RECORDED order={} claimId={} mref={} phase=RECORD_OUTCOME "
                    + "sendState=ACCEPTED_NOT_RECORDED", order(orderCode), claimId, logFields.messageRef(providerMessageId));
            throw new ReadyNotificationNotRecordedException(orderCode);
        }
        log.info("WHATSAPP_READY_ACCEPTED_BY_API order={} claimId={} mref={} sendState=ACCEPTED (aceita pela API; entrega não confirmada)",
                order(orderCode), claimId, logFields.messageRef(providerMessageId));
    }

    private String usablePhoneNumber(Order order, String orderCode) {
        try {
            return phoneNumberNormalizer.normalizeAndValidate(order.getPhoneNumber(), true);
        } catch (IllegalArgumentException ex) {
            throw new PhoneNumberNotAvailableException(orderCode);
        }
    }

    /**
     * Grava o desfecho (com uma nova tentativa em caso de falha). Devolve false se não conseguiu; nesse
     * caso o registro segue "em envio", o que bloqueia novos envios e exige confirmação depois do prazo.
     */
    private boolean recordOutcome(String orderCode, String claimId, ReadyNotificationState state,
                                  String providerMessageId, String failureCode) {
        for (int attempt = 1; attempt <= RECORD_OUTCOME_ATTEMPTS; attempt++) {
            try {
                if (notificationStore.finish(orderCode, claimId, state, providerMessageId, failureCode, clock.instant())) {
                    return true;
                }
                log.error("WHATSAPP_READY_OUTCOME_NOT_STORED order={} state={} reason=CLAIM_NOT_MATCHED attempt={} phase=RECORD_OUTCOME",
                        order(orderCode), state, attempt);
                return false; // a reserva já não é desta tentativa: repetir não adianta
            } catch (RuntimeException ex) {
                log.error("WHATSAPP_READY_OUTCOME_NOT_STORED order={} state={} attempt={} phase=RECORD_OUTCOME errorType={}",
                        order(orderCode), state, attempt, errorType(ex));
            }
        }
        return false;
    }

    /** Código de falha gravado (motivo interno ou código numérico da Meta): só se for um token curto e seguro. */
    private static String code(String failureCode) {
        return WhatsAppLogFields.trace(failureCode);
    }
}
