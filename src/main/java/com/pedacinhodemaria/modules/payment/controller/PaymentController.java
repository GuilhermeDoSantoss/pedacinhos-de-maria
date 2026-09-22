package com.pedacinhodemaria.modules.payment.controller;

import com.pedacinhodemaria.modules.payment.dto.PaymentResponse;
import com.pedacinhodemaria.modules.payment.service.CreatePaymentUseCase;
import com.pedacinhodemaria.modules.payment.service.GetPaymentUseCase;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * Endpoints públicos (sem autenticação) — mesmo tratamento de segurança de
 * OrderController: o orderCode já funciona como capability token do
 * pedido, reaproveitado aqui em vez de criar um mecanismo de acesso novo
 * (ver diagnóstico da Fase 0 — orderAccessToken descartado).
 *
 * NÃO É NECESSÁRIO ALTERAR SecurityConfig: a rota
 * "/api/v1/orders/{orderCode}/payment" já cai sob o matcher existente
 * ".requestMatchers("/api/v1/orders/**").permitAll()" (ver revisão da
 * Fase 1) — adicionar uma regra nova aqui seria redundante.
 *
 * NESTA FASE: este endpoint é isolado — criar/consultar um pagamento aqui
 * não lê nem escreve nada no Order além do valor (totalPrice), e não afeta
 * o fluxo operacional do pedido (cozinha, status). A integração real
 * (Payment PAID → Order confirmado) é uma fase futura.
 */
@RestController
@RequestMapping("/api/v1/orders/{orderCode}/payment")
@RequiredArgsConstructor
@Tag(name = "Payments", description = "Criação e consulta pública de pagamentos de um pedido")
public class PaymentController {

    private final CreatePaymentUseCase createPaymentUseCase;
    private final GetPaymentUseCase getPaymentUseCase;

    @PostMapping
    @Operation(summary = "Cria (ou devolve a tentativa ativa) de pagamento para o pedido")
    public ResponseEntity<PaymentResponse> createPayment(@PathVariable String orderCode) {
        return ResponseEntity.status(HttpStatus.CREATED).body(createPaymentUseCase.execute(orderCode));
    }

    @GetMapping
    @Operation(summary = "Cliente consulta o pagamento mais recente do próprio pedido, para polling de status")
    public ResponseEntity<PaymentResponse> getPayment(@PathVariable String orderCode) {
        return ResponseEntity.ok(getPaymentUseCase.getLatestByOrderCode(orderCode));
    }
}
