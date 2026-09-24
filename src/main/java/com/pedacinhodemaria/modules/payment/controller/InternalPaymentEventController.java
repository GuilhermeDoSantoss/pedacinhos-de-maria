package com.pedacinhodemaria.modules.payment.controller;

import com.pedacinhodemaria.modules.payment.domain.ApplyEventResult;
import com.pedacinhodemaria.modules.payment.domain.PaymentEvent;
import com.pedacinhodemaria.modules.payment.dto.PaymentEventRequest;
import com.pedacinhodemaria.modules.payment.dto.PaymentEventResponse;
import com.pedacinhodemaria.modules.payment.service.ProcessPaymentEventUseCase;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

/**
 * Endpoint interno consumido pela Consumer Lambda — NUNCA pelo cliente ou
 * pela cozinha. Autenticação não é JWT/role (não existe um "usuário" aqui,
 * é uma identidade de máquina): a validação acontece inteiramente em
 * HmacAuthenticationFilter, registrado antes deste controller (ver
 * HmacFilterConfig). Se a requisição chegou até aqui, a assinatura já foi
 * validada — este controller nunca precisa reverificar autenticidade.
 *
 * Delegação direta para ProcessPaymentEventUseCase, já existente e testado
 * na Fase 1 — nenhuma regra de negócio nova é adicionada aqui. Este
 * controller só traduz HTTP <-> chamada de aplicação, mesmo padrão de
 * PaymentController.
 *
 * Toda execução bem-sucedida do use case (mesmo um resultado DUPLICATE ou
 * IGNORED_OUT_OF_ORDER) retorna 200 — esses resultados são comportamento de
 * negócio correto, não falhas. Falhas reais (PaymentNotFoundException,
 * PaymentConcurrencyException) continuam sendo tratadas pelo
 * GlobalExceptionHandler já existente, sem nenhuma mudança nele.
 */
@RestController
@RequestMapping("/internal/payments/{paymentId}/events")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Internal - Payment Events", description = "Recebe eventos de pagamento normalizados, vindos da Consumer Lambda")
public class InternalPaymentEventController {

    private final ProcessPaymentEventUseCase processPaymentEventUseCase;

    @PostMapping
    @Operation(summary = "Aplica um evento de pagamento normalizado ao Payment identificado por paymentId")
    public ResponseEntity<PaymentEventResponse> receiveEvent(@PathVariable String paymentId,
                                                             @Valid @RequestBody PaymentEventRequest request) {
        log.info("INTERNAL_PAYMENT_EVENT_RECEIVED paymentId={} providerEventId={} eventType={} orderCode={}",
                paymentId, request.providerEventId(), request.eventType(), request.orderCode());

        PaymentEvent event = PaymentEvent.builder()
                .providerEventId(request.providerEventId())
                .type(request.eventType())
                .occurredAt(request.occurredAt())
                .receivedAt(Instant.now())
                .build();

        ApplyEventResult result = processPaymentEventUseCase.execute(paymentId, event);

        log.info("INTERNAL_PAYMENT_EVENT_PROCESSED paymentId={} providerEventId={} result={}",
                paymentId, request.providerEventId(), result);

        return ResponseEntity.ok(new PaymentEventResponse(paymentId, result));
    }
}