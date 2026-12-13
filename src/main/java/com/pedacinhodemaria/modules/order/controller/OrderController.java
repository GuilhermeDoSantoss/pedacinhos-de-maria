package com.pedacinhodemaria.modules.order.controller;

import com.pedacinhodemaria.modules.order.service.CreateOrderUseCase;
import com.pedacinhodemaria.modules.order.service.OrderQueryService;
import com.pedacinhodemaria.modules.order.service.PickupTimePolicy;
import com.pedacinhodemaria.modules.order.service.SendOrderReadyWhatsAppMessageUseCase;
import com.pedacinhodemaria.modules.order.dto.CreateOrderRequest;
import com.pedacinhodemaria.modules.order.dto.OrderResponse;
import com.pedacinhodemaria.modules.order.dto.PickupTimePolicyResponse;
import com.pedacinhodemaria.modules.order.dto.PublicOrderResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;

/**
 * Endpoints de pedidos. Criação, consulta pelo orderCode e política de horário são públicos
 * (o cliente nunca faz login) e ficam em SecurityConfig sob /api/v1/orders/**.
 *
 * A consulta pública devolve só PublicOrderResponse: o orderCode é um capability token, então
 * quem o conhece não pode ver telefone nem observação.
 *
 * `sendReadyWhatsAppMessage` é uma ação interna da cozinha: SecurityConfig o restringe a
 * KITCHEN/OWNER com um matcher específico declarado ANTES de /api/v1/orders/**. Manter essa
 * ordem; OrderControllerSecurityTest protege essa regra.
 */
@RestController
@RequestMapping("/api/v1/orders")
@RequiredArgsConstructor
@Tag(name = "Orders", description = "Criação e consulta pública de pedidos")
public class OrderController {

    private final CreateOrderUseCase createOrderUseCase;
    private final OrderQueryService orderQueryService;
    private final PickupTimePolicy pickupTimePolicy;
    private final SendOrderReadyWhatsAppMessageUseCase sendOrderReadyWhatsAppMessageUseCase;

    @PostMapping
    @Operation(summary = "Cria um pedido e notifica a cozinha em tempo real")
    public ResponseEntity<OrderResponse> createOrder(
            @Valid @RequestBody CreateOrderRequest request,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey) {
        // Com a chave, repetir a mesma tentativa (novo clique, nova tentativa após timeout) devolve o MESMO pedido.
        OrderResponse response = idempotencyKey == null
                ? createOrderUseCase.execute(request)
                : createOrderUseCase.execute(request, idempotencyKey);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @GetMapping("/{orderCode}")
    @Operation(summary = "Consulta pública do pedido pelo orderCode; devolve só a visão pública, sem telefone nem observação")
    public ResponseEntity<PublicOrderResponse> getOrder(@PathVariable String orderCode) {
        return ResponseEntity.ok(orderQueryService.getByOrderCode(orderCode));
    }

    @GetMapping("/pickup-time-policy")
    @Operation(summary = "Expõe a janela de horário de retirada válida para o frontend")
    public ResponseEntity<PickupTimePolicyResponse> getPickupTimePolicy() {
        return ResponseEntity.ok(new PickupTimePolicyResponse(
                pickupTimePolicy.getOpeningTime().toString(),
                pickupTimePolicy.getClosingTime().toString()
        ));
    }

    @PostMapping("/{orderCode}/whatsapp-ready-message")
    @Operation(summary = "Aviso de pedido pronto por WhatsApp (KITCHEN/OWNER). 204 = aceito pela API do WhatsApp, não entregue. "
            + "Só com o pedido em READY. 409 se já enviado, em andamento ou fora de READY; 428 se pode ter havido "
            + "envio anterior (repetir exige confirmResend=true); 422 sem telefone; 502/504 se o WhatsApp recusar "
            + "ou não confirmar")
    public ResponseEntity<Void> sendReadyWhatsAppMessage(
            @PathVariable String orderCode,
            @RequestParam(name = "confirmResend", defaultValue = "false") boolean confirmResend,
            Principal principal) {
        String requestedBy = principal == null ? null : principal.getName();
        try {
            sendOrderReadyWhatsAppMessageUseCase.execute(orderCode, confirmResend, requestedBy);
        } catch (RuntimeException ex) {
            // falha sem contrato HTTP próprio vira 500 genérico sem a exceção original (ver WhatsAppErrorResponses)
            throw WhatsAppEndpointFailureException.translate("READY_MESSAGE", ex);
        }
        return ResponseEntity.noContent().build();
    }
}