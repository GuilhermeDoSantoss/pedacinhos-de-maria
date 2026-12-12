package com.pedacinhodemaria.modules.payment.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.pedacinhodemaria.config.HmacAuthenticationFilter;
import com.pedacinhodemaria.config.HmacSignatureVerifier;
import com.pedacinhodemaria.modules.payment.domain.ApplyEventResult;
import com.pedacinhodemaria.modules.payment.domain.PaymentEvent;
import com.pedacinhodemaria.modules.payment.service.ProcessPaymentEventUseCase;
import com.pedacinhodemaria.shared.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * S38.1 — encadeia o HmacAuthenticationFilter real, com teto de corpo, na frente
 * do InternalPaymentEventController real (MockMvc standalone). Complementa
 * InternalPaymentEventEndpointIntegrationTest sem alterá-lo. É teste MockMvc:
 * não comprova o transporte HTTP real.
 */
class InternalPaymentEventBodyLimitIntegrationTest {

    private static final String SECRET = "test-secret-limite-integracao";
    private static final String PAYMENT_ID = "5c1e9e2a-6b3e-4b9b-9c3a-1a2b3c4d5e6f";
    private static final int LIMIT = 4096;

    private ProcessPaymentEventUseCase processPaymentEventUseCase;
    private MockMvc mockMvc;
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        processPaymentEventUseCase = mock(ProcessPaymentEventUseCase.class);
        InternalPaymentEventController controller = new InternalPaymentEventController(processPaymentEventUseCase);
        HmacAuthenticationFilter filter = new HmacAuthenticationFilter(new HmacSignatureVerifier(SECRET), LIMIT);

        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .addFilters(filter)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
        objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
    }

    @Test
    void payloadGrandeMasDentroDoLimiteContinuaChegandoAoController() throws Exception {
        when(processPaymentEventUseCase.execute(anyString(), any(PaymentEvent.class)))
                .thenReturn(ApplyEventResult.APPLIED);
        String body = eventBodyWithPayloadOf(2000);
        long timestamp = Instant.now().getEpochSecond();

        mockMvc.perform(post("/internal/payments/{paymentId}/events", PAYMENT_ID)
                        .contentType("application/json")
                        .header("X-Timestamp", String.valueOf(timestamp))
                        .header("X-Signature", sign(body, timestamp))
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result").value("APPLIED"));

        verify(processPaymentEventUseCase).execute(anyString(), any(PaymentEvent.class));
    }

    @Test
    void corpoAcimaDoLimiteRetorna413ENaoAlcancaOUseCase() throws Exception {
        String body = eventBodyWithPayloadOf(LIMIT * 2);
        long timestamp = Instant.now().getEpochSecond();

        mockMvc.perform(post("/internal/payments/{paymentId}/events", PAYMENT_ID)
                        .contentType("application/json")
                        .header("X-Timestamp", String.valueOf(timestamp))
                        .header("X-Signature", sign(body, timestamp))
                        .content(body))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.status").value(413))
                .andExpect(jsonPath("$.error").value("Payload Too Large"));

        verify(processPaymentEventUseCase, never()).execute(anyString(), any(PaymentEvent.class));
    }

    @Test
    void corpoGrandeSemAssinaturaRetorna401ENaoAlcancaOUseCase() throws Exception {
        String body = eventBodyWithPayloadOf(LIMIT * 2);

        mockMvc.perform(post("/internal/payments/{paymentId}/events", PAYMENT_ID)
                        .contentType("application/json")
                        .content(body))
                .andExpect(status().isUnauthorized());

        verify(processPaymentEventUseCase, never()).execute(anyString(), any(PaymentEvent.class));
    }

    private String eventBodyWithPayloadOf(int payloadChars) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("raw", "p".repeat(payloadChars));
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("providerEventId", "mp-evt-limite");
        event.put("eventType", "PAYMENT_APPROVED");
        event.put("occurredAt", "2026-09-23T14:32:10Z");
        event.put("provider", "SANDBOX");
        event.put("orderCode", "PM-7X2K9");
        event.put("payload", payload);
        return objectMapper.writeValueAsString(event);
    }

    private String sign(String body, long timestamp) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        mac.update((timestamp + ".").getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
    }
}
