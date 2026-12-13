package com.pedacinhodemaria.modules.order.webhook;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pedacinhodemaria.modules.order.domain.WhatsAppOptOutSource;
import com.pedacinhodemaria.modules.order.service.DeliveryStatusStore;
import com.pedacinhodemaria.modules.order.service.WhatsAppLogFields;
import com.pedacinhodemaria.modules.order.service.WhatsAppOptOutStore;
import com.pedacinhodemaria.modules.order.webhook.ParsedWebhook.StatusEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * Processa um POST do webhook JÁ autenticado (assinatura validada pelo filtro). Acompanha apenas o envio de avisos
 * (status de entrega) e registra pedidos de parar de receber. Não conhece pedidos, pagamentos nem a cozinha: não
 * há como um evento de entrega alterar o estado READY, o financeiro ou o fluxo do pedido.
 *
 * Política de resposta, pensada para a reentrega da Meta (reenvia imediatamente e depois por até 7 dias o que não
 * receber 200, em lotes de até 1.000 eventos):
 *  - OK: tudo foi gravado ou é repetido, atrasado ou desconhecido (reenviar não mudaria nada);
 *  - RETRY_LATER: uma gravação falhou ou a tentativa ainda está sendo registrada; a Meta reenvia e o processamento
 *    idempotente aplica o que faltou sem duplicar;
 *  - BAD_REQUEST: o corpo não é um JSON de objeto; reenviar não resolve.
 * Um evento ruim não impede os demais do lote. Nada do conteúdo da conversa é logado ou gravado.
 *
 * Logs: contadores por lote; por evento, só os sem correspondência (com limite por lote) e as falhas de gravação,
 * com código do pedido mascarado, referência opaca da mensagem (mref, igual à do envio com o mesmo app secret) e tipo
 * do erro. Nunca telefone, wa_id, texto, id da mensagem, código completo ou a exceção.
 */
@Service
public class WhatsAppWebhookService {

    public enum Outcome {
        OK,
        BAD_REQUEST,
        RETRY_LATER
    }

    /** Um pouco acima do prazo de reserva do envio (60 s): cobre o intervalo entre aceitar na Meta e gravar o id. */
    static final Duration PENDING_WINDOW = Duration.ofSeconds(120);

    private static final Logger log = LoggerFactory.getLogger(WhatsAppWebhookService.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** Linhas WHATSAPP_WEBHOOK_UNMATCHED por lote (até 1.000 eventos); o total segue no resumo do lote. */
    static final int MAX_UNMATCHED_LOG_LINES = 20;

    private final DeliveryStatusStore deliveryStatusStore;
    private final WhatsAppOptOutStore optOutStore;
    private final Clock clock;
    private final WhatsAppLogFields logFields;

    /** Sem app secret: os logs não correlacionam mensagens (mref=unavailable). */
    public WhatsAppWebhookService(DeliveryStatusStore deliveryStatusStore, WhatsAppOptOutStore optOutStore, Clock clock) {
        this(deliveryStatusStore, optOutStore, clock, null);
    }

    /** @param appSecret o mesmo app secret que valida a assinatura, e que o envio usa para a mref */
    @Autowired
    public WhatsAppWebhookService(DeliveryStatusStore deliveryStatusStore, WhatsAppOptOutStore optOutStore, Clock clock,
                                  @Value("${app.whatsapp.app-secret:}") String appSecret) {
        this.deliveryStatusStore = deliveryStatusStore;
        this.optOutStore = optOutStore;
        this.clock = clock;
        this.logFields = WhatsAppLogFields.fromAppSecret(appSecret);
    }

    public Outcome process(byte[] body) {
        JsonNode root;
        try {
            root = MAPPER.readTree(body);
        } catch (IOException ex) {
            log.warn("WHATSAPP_WEBHOOK_BAD_JSON");
            return Outcome.BAD_REQUEST;
        }
        if (root == null || !root.isObject()) {
            log.warn("WHATSAPP_WEBHOOK_BAD_JSON");
            return Outcome.BAD_REQUEST;
        }

        ParsedWebhook parsed = WhatsAppWebhookParser.parse(root);
        Instant now = clock.instant();
        boolean retry = false;
        int applied = 0;
        int duplicates = 0;
        int unknown = 0;
        int pending = 0;
        int unmatchedLogged = 0;

        for (StatusEvent event : parsed.statuses()) {
            try {
                DeliveryStatusStore.Result result = deliveryStatusStore.apply(event.orderCode(), event.messageId(),
                        event.status(), event.eventAt(), event.errorCode(), now, PENDING_WINDOW);
                switch (result) {
                    case APPLIED -> applied++;
                    case DUPLICATE_OR_STALE -> duplicates++;
                    case UNKNOWN_MESSAGE -> unknown++;
                    case PENDING_ATTEMPT -> {
                        pending++;
                        retry = true;
                    }
                }
                if ((result == DeliveryStatusStore.Result.UNKNOWN_MESSAGE || result == DeliveryStatusStore.Result.PENDING_ATTEMPT)
                        && unmatchedLogged++ < MAX_UNMATCHED_LOG_LINES) {
                    // permite casar com WHATSAPP_READY_ACCEPTED_BUT_NOT_RECORDED do envio pela mref
                    log.info("WHATSAPP_WEBHOOK_UNMATCHED order={} mref={} status={} result={}",
                            WhatsAppLogFields.order(event.orderCode()), logFields.messageRef(event.messageId()), event.status(), result);
                }
            } catch (RuntimeException ex) {
                log.error("WHATSAPP_WEBHOOK_STATUS_NOT_STORED order={} mref={} status={} phase=WEBHOOK_STATUS errorType={}",
                        WhatsAppLogFields.order(event.orderCode()), logFields.messageRef(event.messageId()), event.status(),
                        WhatsAppLogFields.errorType(ex));
                retry = true;
            }
        }
        int optOuts = 0;
        for (String key : parsed.optOutKeys()) {
            try {
                optOutStore.optOut(key, now, WhatsAppOptOutSource.CUSTOMER_REPLY, null, null);
                optOuts++;
            } catch (RuntimeException ex) {
                log.error("WHATSAPP_WEBHOOK_OPT_OUT_NOT_STORED phase=WEBHOOK_OPT_OUT errorType={}", WhatsAppLogFields.errorType(ex));
                retry = true;
            }
        }

        log.info("WHATSAPP_WEBHOOK_PROCESSED applied={} duplicatesOrStale={} unknownMessage={} pendingAttempt={} optOuts={} "
                        + "unmappableOptOuts={} ignored={} retry={}",
                applied, duplicates, unknown, pending, optOuts, parsed.unmappableOptOuts(), parsed.ignored(), retry);
        return retry ? Outcome.RETRY_LATER : Outcome.OK;
    }
}
