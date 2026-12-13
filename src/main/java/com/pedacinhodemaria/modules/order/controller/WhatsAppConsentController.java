package com.pedacinhodemaria.modules.order.controller;

import com.pedacinhodemaria.modules.order.service.RevokeWhatsAppConsentUseCase;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;

/**
 * Revogação do aviso por WhatsApp registrada pela equipe. A rota fica sob /api/v1/orders/**, que é pública por
 * padrão, então SecurityConfig a restringe a KITCHEN/OWNER com um matcher específico ANTES do genérico.
 * WhatsAppConsentControllerSecurityTest protege essa regra.
 */
@RestController
@RequestMapping("/api/v1/orders")
@RequiredArgsConstructor
@Tag(name = "Pedidos")
public class WhatsAppConsentController {

    private final RevokeWhatsAppConsentUseCase revokeWhatsAppConsentUseCase;

    @PostMapping("/{orderCode}/whatsapp-opt-out")
    @Operation(summary = "Registra que o cliente não quer mais avisos por WhatsApp (KITCHEN/OWNER). "
            + "Vale para o telefone do pedido; 204 mesmo se já estava registrado")
    public ResponseEntity<Void> revoke(@PathVariable String orderCode, Principal principal) {
        String requestedBy = principal == null ? null : principal.getName();
        try {
            revokeWhatsAppConsentUseCase.execute(orderCode, requestedBy);
        } catch (RuntimeException ex) {
            // falha sem contrato HTTP próprio vira 500 genérico sem a exceção original (ver WhatsAppErrorResponses)
            throw WhatsAppEndpointFailureException.translate("OPT_OUT", ex);
        }
        return ResponseEntity.noContent().build();
    }
}
