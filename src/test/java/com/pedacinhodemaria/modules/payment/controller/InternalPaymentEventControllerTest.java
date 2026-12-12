package com.pedacinhodemaria.modules.payment.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.pedacinhodemaria.modules.payment.domain.ApplyEventResult;
import com.pedacinhodemaria.modules.payment.domain.PaymentEvent;
import com.pedacinhodemaria.modules.payment.domain.PaymentEventType;
import com.pedacinhodemaria.modules.payment.service.ProcessPaymentEventUseCase;
import com.pedacinhodemaria.shared.exception.GlobalExceptionHandler;
import com.pedacinhodemaria.shared.exception.PaymentConcurrencyException;
import com.pedacinhodemaria.shared.exception.PaymentNotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Testes de contrato do endpoint, isolados do filtro HMAC (que já tem
 * cobertura própria em HmacAuthenticationFilterTest) e da infraestrutura
 * Spring completa — MockMvc standalone com o controller real + o
 * GlobalExceptionHandler real, ProcessPaymentEventUseCase mockado.
 */
class InternalPaymentEventControllerTest {

    private static final String PAYMENT_ID = "5c1e9e2a-6b3e-4b9b-9c3a-1a2b3c4d5e6f";

    private ProcessPaymentEventUseCase processPaymentEventUseCase;
    private MockMvc mockMvc;
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        processPaymentEventUseCase = mock(ProcessPaymentEventUseCase.class);
        InternalPaymentEventController controller = new InternalPaymentEventController(processPaymentEventUseCase);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
        objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
    }

    @Test
    void retorna200ComResultApplicadoQuandoEventoENovo() throws Exception {
        when(processPaymentEventUseCase.execute(eq(PAYMENT_ID), any(PaymentEvent.class)))
                .thenReturn(ApplyEventResult.APPLIED);

        mockMvc.perform(post("/internal/payments/{paymentId}/events", PAYMENT_ID)
                        .contentType("application/json")
                        .content(validRequestJson("PAYMENT_APPROVED")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paymentId").value(PAYMENT_ID))
                .andExpect(jsonPath("$.result").value("APPLIED"));
    }

    @Test
    void retorna200ComResultDuplicateSemTratarComoErro() throws Exception {
        when(processPaymentEventUseCase.execute(eq(PAYMENT_ID), any(PaymentEvent.class)))
                .thenReturn(ApplyEventResult.DUPLICATE);

        mockMvc.perform(post("/internal/payments/{paymentId}/events", PAYMENT_ID)
                        .contentType("application/json")
                        .content(validRequestJson("PAYMENT_APPROVED")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result").value("DUPLICATE"));
    }

    @Test
    void retorna400QuandoProviderEventIdEstaAusente() throws Exception {
        String invalidJson = """
                {
                  "eventType": "PAYMENT_APPROVED",
                  "occurredAt": "2026-09-23T14:32:10Z",
                  "provider": "SANDBOX"
                }
                """;

        mockMvc.perform(post("/internal/payments/{paymentId}/events", PAYMENT_ID)
                        .contentType("application/json")
                        .content(invalidJson))
                .andExpect(status().isBadRequest());
    }

    @Test
    void retorna400QuandoEventTypeNaoCorrespondeANenhumaConstanteDoEnum() throws Exception {
        // Regressão do gap encontrado na auditoria: antes da correção em
        // GlobalExceptionHandler, isso caía no handler genérico e virava 500.
        String invalidJson = """
                {
                  "providerEventId": "mp-evt-1",
                  "eventType": "LIXO_QUE_NAO_EXISTE",
                  "occurredAt": "2026-09-23T14:32:10Z",
                  "provider": "SANDBOX"
                }
                """;

        mockMvc.perform(post("/internal/payments/{paymentId}/events", PAYMENT_ID)
                        .contentType("application/json")
                        .content(invalidJson))
                .andExpect(status().isBadRequest());

        verify(processPaymentEventUseCase, never()).execute(anyString(), any(PaymentEvent.class));
    }

    @Test
    void retorna400QuandoOccurredAtNaoEUmaDataValida() throws Exception {
        // Mesmo gap — occurredAt com formato que o Jackson não consegue
        // desserializar para Instant também caía em 500 antes da correção.
        String invalidJson = """
                {
                  "providerEventId": "mp-evt-1",
                  "eventType": "PAYMENT_APPROVED",
                  "occurredAt": "isso nao e uma data",
                  "provider": "SANDBOX"
                }
                """;

        mockMvc.perform(post("/internal/payments/{paymentId}/events", PAYMENT_ID)
                        .contentType("application/json")
                        .content(invalidJson))
                .andExpect(status().isBadRequest());

        verify(processPaymentEventUseCase, never()).execute(anyString(), any(PaymentEvent.class));
    }

    @Test
    void retorna404QuandoPaymentNaoExiste() throws Exception {
        when(processPaymentEventUseCase.execute(eq(PAYMENT_ID), any(PaymentEvent.class)))
                .thenThrow(new PaymentNotFoundException(PAYMENT_ID));

        mockMvc.perform(post("/internal/payments/{paymentId}/events", PAYMENT_ID)
                        .contentType("application/json")
                        .content(validRequestJson("PAYMENT_APPROVED")))
                .andExpect(status().isNotFound());
    }

    @Test
    void retorna409QuandoHaConcorrenciaPersistente() throws Exception {
        when(processPaymentEventUseCase.execute(eq(PAYMENT_ID), any(PaymentEvent.class)))
                .thenThrow(new PaymentConcurrencyException(PAYMENT_ID));

        mockMvc.perform(post("/internal/payments/{paymentId}/events", PAYMENT_ID)
                        .contentType("application/json")
                        .content(validRequestJson("PAYMENT_APPROVED")))
                .andExpect(status().isConflict());
    }

    @Test
    void montaPaymentEventComOsCamposCorretosAntesDeDelegarAoUseCase() throws Exception {
        when(processPaymentEventUseCase.execute(anyString(), any(PaymentEvent.class)))
                .thenReturn(ApplyEventResult.APPLIED);

        mockMvc.perform(post("/internal/payments/{paymentId}/events", PAYMENT_ID)
                        .contentType("application/json")
                        .content(validRequestJson("PAYMENT_FAILED")))
                .andExpect(status().isOk());

        ArgumentCaptor<PaymentEvent> eventCaptor = ArgumentCaptor.forClass(PaymentEvent.class);
        verify(processPaymentEventUseCase).execute(eq(PAYMENT_ID), eventCaptor.capture());

        PaymentEvent captured = eventCaptor.getValue();
        assertThat(captured.getProviderEventId()).isEqualTo("mp-evt-8f3a2b91");
        assertThat(captured.getType()).isEqualTo(PaymentEventType.PAYMENT_FAILED);
        assertThat(captured.getOccurredAt()).isEqualTo(Instant.parse("2026-09-23T14:32:10Z"));
        assertThat(captured.getReceivedAt()).isNotNull();
    }

    private String validRequestJson(String eventType) throws Exception {
        return objectMapper.writeValueAsString(Map.of(
                "providerEventId", "mp-evt-8f3a2b91",
                "eventType", eventType,
                "occurredAt", "2026-09-23T14:32:10Z",
                "provider", "SANDBOX",
                "orderCode", "PM-7X2K9"
        ));
    }
}