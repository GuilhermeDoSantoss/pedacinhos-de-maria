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
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Diferente de InternalPaymentEventControllerTest (que testa o controller
 * isolado, sem filtro nenhum) e de HmacAuthenticationFilterTest (que testa
 * o filtro isolado, sem controller real atrás dele), este teste encadeia
 * os dois de verdade — HmacAuthenticationFilter real, na frente do
 * InternalPaymentEventController real — usando
 * StandaloneMockMvcBuilder#addFilters, para provar que
 * CachedBodyHttpServletRequest não consome o corpo antes do Jackson
 * desserializar o @RequestBody. Sem essa prova, a garantia de que "o body
 * continua disponível para o controller" ficava só na leitura do código,
 * nunca verificada automaticamente.
 */
class InternalPaymentEventEndpointIntegrationTest {

    private static final String SECRET = "test-secret-integration";
    private static final String PAYMENT_ID = "5c1e9e2a-6b3e-4b9b-9c3a-1a2b3c4d5e6f";

    private ProcessPaymentEventUseCase processPaymentEventUseCase;
    private MockMvc mockMvc;
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        processPaymentEventUseCase = mock(ProcessPaymentEventUseCase.class);
        InternalPaymentEventController controller = new InternalPaymentEventController(processPaymentEventUseCase);
        HmacAuthenticationFilter filter = new HmacAuthenticationFilter(new HmacSignatureVerifier(SECRET));

        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .addFilters(filter)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
        objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
    }

    @Test
    void corpoChegaIntactoAoControllerQuandoAssinaturaEValida() throws Exception {
        when(processPaymentEventUseCase.execute(anyString(), any(PaymentEvent.class)))
                .thenReturn(ApplyEventResult.APPLIED);

        String body = objectMapper.writeValueAsString(Map.of(
                "providerEventId", "mp-evt-integration",
                "eventType", "PAYMENT_APPROVED",
                "occurredAt", "2026-09-23T14:32:10Z",
                "provider", "SANDBOX",
                "orderCode", "PM-7X2K9"
        ));
        long timestamp = Instant.now().getEpochSecond();

        mockMvc.perform(post("/internal/payments/{paymentId}/events", PAYMENT_ID)
                        .contentType("application/json")
                        .header("X-Timestamp", String.valueOf(timestamp))
                        .header("X-Signature", sign(body, timestamp))
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paymentId").value(PAYMENT_ID))
                .andExpect(jsonPath("$.result").value("APPLIED"));

        // Prova concreta de que o corpo não foi perdido nem corrompido: o
        // use case foi chamado com o providerEventId REAL do JSON enviado —
        // se CachedBodyHttpServletRequest estivesse quebrado (corpo vazio
        // após o filtro), o Jackson falharia a desserialização e isto nunca
        // seria alcançado (o teste falharia no status().isOk() acima).
        verify(processPaymentEventUseCase).execute(eq(PAYMENT_ID),
                argThat(event -> "mp-evt-integration".equals(event.getProviderEventId())));
    }

    @Test
    void filtroRejeitaAntesDoControllerQuandoAssinaturaEInvalida() throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "providerEventId", "mp-evt-integration",
                "eventType", "PAYMENT_APPROVED",
                "occurredAt", "2026-09-23T14:32:10Z",
                "provider", "SANDBOX"
        ));
        long timestamp = Instant.now().getEpochSecond();

        mockMvc.perform(post("/internal/payments/{paymentId}/events", PAYMENT_ID)
                        .contentType("application/json")
                        .header("X-Timestamp", String.valueOf(timestamp))
                        .header("X-Signature", "assinatura-forjada")
                        .content(body))
                .andExpect(status().isUnauthorized());

        // O controller nunca é alcançado — o filtro barrou antes.
        verify(processPaymentEventUseCase, never()).execute(anyString(), any(PaymentEvent.class));
    }

    private String sign(String body, long timestamp) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        mac.update((timestamp + ".").getBytes(StandardCharsets.UTF_8));
        byte[] result = mac.doFinal(body.getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(result);
    }
}