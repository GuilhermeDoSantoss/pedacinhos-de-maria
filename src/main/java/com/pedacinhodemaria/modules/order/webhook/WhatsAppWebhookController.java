package com.pedacinhodemaria.modules.order.webhook;

import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Endpoint do webhook da WhatsApp Cloud API. Público (a Meta não usa JWT) e protegido por duas provas diferentes:
 *  - GET: handshake de inscrição, por verify token e challenge;
 *  - POST: assinatura HMAC dos eventos, validada por WhatsAppWebhookFilter. O controller ainda exige a marca que o
 *    filtro deixa na requisição, então um POST que não passou pelo filtro nunca é processado.
 * Fora do prefixo /api de propósito, como /internal/payments: não herda as regras de CORS e de limite da API pública.
 */
@RestController
@RequestMapping("/webhooks/whatsapp")
@Hidden
public class WhatsAppWebhookController {

    private final WhatsAppWebhookSettings settings;
    private final WhatsAppWebhookService service;

    public WhatsAppWebhookController(WhatsAppWebhookSettings settings, WhatsAppWebhookService service) {
        this.settings = settings;
        this.service = service;
    }

    @GetMapping(produces = MediaType.TEXT_PLAIN_VALUE)
    public ResponseEntity<String> verify(@RequestParam(name = "hub.mode", required = false) String mode,
                                         @RequestParam(name = "hub.verify_token", required = false) String token,
                                         @RequestParam(name = "hub.challenge", required = false) String challenge) {
        WhatsAppWebhookVerification.Result result = WhatsAppWebhookVerification.verify(settings, mode, token, challenge);
        return switch (result.outcome()) {
            case OK -> ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).body(result.challenge());
            case NOT_CONFIGURED -> ResponseEntity.status(503).build();
            case REJECTED -> ResponseEntity.status(403).build();
        };
    }

    @PostMapping
    public ResponseEntity<Void> receive(HttpServletRequest request, @RequestBody byte[] body) {
        if (!Boolean.TRUE.equals(request.getAttribute(WhatsAppWebhookFilter.VERIFIED_ATTRIBUTE))) {
            return ResponseEntity.status(403).build();
        }
        return switch (service.process(body)) {
            case OK -> ResponseEntity.ok().build();
            case BAD_REQUEST -> ResponseEntity.badRequest().build();
            case RETRY_LATER -> ResponseEntity.status(503).build();
        };
    }
}
