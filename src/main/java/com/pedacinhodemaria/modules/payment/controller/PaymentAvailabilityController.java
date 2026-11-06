package com.pedacinhodemaria.modules.payment.controller;

import com.pedacinhodemaria.modules.payment.dto.PaymentAvailabilityResponse;
import com.pedacinhodemaria.modules.payment.service.OnlinePaymentAvailability;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;

/** Consulta pública, somente leitura e sem dados pessoais, usada antes de oferecer o PIX ao cliente. */
@RestController
@RequestMapping("/api/v1/payments/availability")
@RequiredArgsConstructor
@Tag(name = "Payments", description = "Disponibilidade do pagamento online")
public class PaymentAvailabilityController {

    private final OnlinePaymentAvailability availability;

    @GetMapping
    @Operation(summary = "Informa se o pagamento online (PIX) está disponível")
    public ResponseEntity<PaymentAvailabilityResponse> get() {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(Duration.ofSeconds(15)).cachePublic())
                .body(new PaymentAvailabilityResponse(availability.isAvailable()));
    }
}
