package com.pedacinhodemaria.modules.order.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.domain.OrderType;
import com.pedacinhodemaria.modules.order.domain.PaymentMethod;
import com.pedacinhodemaria.modules.order.domain.PaymentMode;
import com.pedacinhodemaria.modules.order.domain.TimerState;
import com.pedacinhodemaria.modules.order.dto.CreateOrderRequest;
import com.pedacinhodemaria.modules.order.dto.OrderResponse;
import com.pedacinhodemaria.modules.order.dto.PublicOrderResponse;
import com.pedacinhodemaria.modules.order.service.CreateOrderUseCase;
import com.pedacinhodemaria.modules.order.service.OrderQueryService;
import com.pedacinhodemaria.modules.order.service.PickupTimePolicy;
import com.pedacinhodemaria.modules.order.service.SendOrderReadyWhatsAppMessageUseCase;
import com.pedacinhodemaria.shared.exception.GlobalExceptionHandler;
import com.pedacinhodemaria.shared.exception.InvalidPaymentModeException;
import com.pedacinhodemaria.shared.exception.InvalidPhoneNumberException;
import com.pedacinhodemaria.shared.exception.OrderNotFoundException;
import com.pedacinhodemaria.shared.exception.OrderNotReadyForNotificationException;
import com.pedacinhodemaria.shared.exception.PhoneNumberNotAvailableException;
import com.pedacinhodemaria.shared.exception.ReadyNotificationConfirmationRequiredException;
import com.pedacinhodemaria.shared.exception.ReadyNotificationConflictException;
import com.pedacinhodemaria.shared.exception.ReadyNotificationNotRecordedException;
import com.pedacinhodemaria.shared.exception.WhatsAppDisabledException;
import com.pedacinhodemaria.shared.exception.WhatsAppMessageRejectedException;
import com.pedacinhodemaria.shared.exception.WhatsAppResultUnknownException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.LocalTime;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * MockMvc standalone (não @WebMvcTest) — não sobe contexto Spring, monta só
 * este controller com os mocks. Mais rápido e mais isolado; a validação de
 * segurança (rotas públicas) já é coberta pela leitura de SecurityConfig, não
 * precisa de um teste de integração completo só para confirmar isso de novo.
 * O GlobalExceptionHandler é registrado manualmente aqui — sem isso, o
 * MockMvc devolveria o 500 padrão do Spring em vez do nosso ApiError.
 */
@ExtendWith(MockitoExtension.class)
class OrderControllerTest {

    @Mock private CreateOrderUseCase createOrderUseCase;
    @Mock private OrderQueryService orderQueryService;
    @Mock private PickupTimePolicy pickupTimePolicy;
    @Mock private SendOrderReadyWhatsAppMessageUseCase sendOrderReadyWhatsAppMessageUseCase;

    private MockMvc mockMvc;
    private final ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());

    @BeforeEach
    void setUp() {
        OrderController controller = new OrderController(
                createOrderUseCase, orderQueryService, pickupTimePolicy, sendOrderReadyWhatsAppMessageUseCase);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    private OrderResponse sampleResponse() {
        return new OrderResponse("PM-ABCDE", "Maria Silva", "Feijoada", new BigDecimal("28.90"), 30,
                "Arroz", BigDecimal.ZERO, List.of(), List.of(), new BigDecimal("28.90"),
                LocalTime.of(19, 30), OrderType.DINE_IN, null, PaymentMethod.PIX, PaymentMode.AT_COUNTER, null, null,
                OrderStatus.RECEIVED, TimerState.GREEN, java.time.Instant.now(), null);
    }

    private CreateOrderRequest requestWith(PaymentMethod method, PaymentMode mode) {
        return new CreateOrderRequest("Maria Silva", "meal-1", "side-1", null, null,
                LocalTime.of(19, 30), OrderType.DINE_IN, null, method, null, null, mode);
    }

    @Test
    void createOrderReturns201WithBodyOnValidRequest() throws Exception {
        var request = new CreateOrderRequest("Maria Silva", "meal-1", "side-1", null, null,
                LocalTime.of(19, 30), OrderType.DINE_IN, null, PaymentMethod.PIX, null, null);

        when(createOrderUseCase.execute(any())).thenReturn(sampleResponse());

        mockMvc.perform(post("/api/v1/orders")
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.orderCode").value("PM-ABCDE"))
                .andExpect(jsonPath("$.mealName").value("Feijoada"));
    }

    private static final String CONSENT_ORDER_JSON = "{\"customerName\":\"Maria Silva\",\"mealId\":\"meal-1\",\"sideDishId\":\"side-1\","
            + "\"pickupTime\":\"19:30\",\"orderType\":\"TAKEAWAY\",\"paymentMethod\":\"PIX\",\"phoneNumber\":\"21999998888\"";

    @Test
    void anInvalidOptionalConsentVersionNeverBlocksTheOrderAndIsNotKept() throws Exception {
        when(createOrderUseCase.execute(any())).thenReturn(sampleResponse());
        String hugeVersion = "x".repeat(10_000);

        mockMvc.perform(post("/api/v1/orders").contentType("application/json")
                        .content(CONSENT_ORDER_JSON + ",\"whatsappOptIn\":true,\"whatsappConsentTextVersion\":\"" + hugeVersion + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.orderCode").value("PM-ABCDE"));

        org.mockito.ArgumentCaptor<CreateOrderRequest> captor = org.mockito.ArgumentCaptor.forClass(CreateOrderRequest.class);
        verify(createOrderUseCase).execute(captor.capture());
        org.junit.jupiter.api.Assertions.assertNull(captor.getValue().whatsappConsentTextVersion(), "valor arbitrário não é repassado");
        org.junit.jupiter.api.Assertions.assertNull(com.pedacinhodemaria.modules.order.domain.WhatsAppConsent.evaluate(
                captor.getValue().whatsappOptIn(), captor.getValue().whatsappConsentTextVersion(),
                captor.getValue().orderType(), true, java.time.Instant.now()), "versão inválida não autoriza");
    }

    @Test
    void invalidTypesOfTheConsentFieldsNeverBlockTheOrderEither() throws Exception {
        when(createOrderUseCase.execute(any())).thenReturn(sampleResponse());

        for (String fields : new String[]{
                ",\"whatsappOptIn\":\"true\",\"whatsappConsentTextVersion\":\"v1\"",
                ",\"whatsappOptIn\":true,\"whatsappConsentTextVersion\":123",
                ",\"whatsappOptIn\":[1],\"whatsappConsentTextVersion\":{\"a\":1}",
                ""}) {
            mockMvc.perform(post("/api/v1/orders").contentType("application/json").content(CONSENT_ORDER_JSON + fields + "}"))
                    .andExpect(status().isCreated());
        }
    }

    @Test
    void anOldClientWithoutAnyConsentFieldKeepsWorking() throws Exception {
        when(createOrderUseCase.execute(any())).thenReturn(sampleResponse());

        mockMvc.perform(post("/api/v1/orders").contentType("application/json").content(CONSENT_ORDER_JSON + "}"))
                .andExpect(status().isCreated());
    }

    @Test
    void createOrderReturns400WhenCustomerNameIsBlank() throws Exception {
        // Exercita o @Valid de verdade através do MockMvc — diferente dos
        // testes de CreateOrderUseCase, que chamam o use case diretamente e
        // nunca passam pela camada de Bean Validation do Spring MVC.
        var invalidRequest = new CreateOrderRequest("", "meal-1", "side-1", null, null,
                LocalTime.of(19, 30), OrderType.DINE_IN, null, PaymentMethod.PIX, null, null);

        mockMvc.perform(post("/api/v1/orders")
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(invalidRequest)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void createOrderReturns400WhenTakeawayOrderIsMissingPhoneNumber() throws Exception {
        var request = new CreateOrderRequest("Maria Silva", "meal-1", "side-1", null, null,
                LocalTime.of(19, 30), OrderType.TAKEAWAY, null, PaymentMethod.PIX, null, null);

        when(createOrderUseCase.execute(any())).thenThrow(new InvalidPhoneNumberException(
                "O telefone é obrigatório para pedidos para viagem."));

        mockMvc.perform(post("/api/v1/orders")
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("O telefone é obrigatório para pedidos para viagem."));
    }

    @Test
    void createOrderAcceptsOnlinePaymentModeWithPix() throws Exception {
        when(createOrderUseCase.execute(any())).thenReturn(sampleResponse());

        mockMvc.perform(post("/api/v1/orders")
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(requestWith(PaymentMethod.PIX, PaymentMode.ONLINE))))
                .andExpect(status().isCreated());

        verify(createOrderUseCase).execute(argThat(request -> request.paymentMode() == PaymentMode.ONLINE));
    }

    @Test
    void createOrderReturns400WhenOnlineModeIsNotPix() throws Exception {
        when(createOrderUseCase.execute(any())).thenThrow(new InvalidPaymentModeException("O pagamento online só aceita PIX"));

        mockMvc.perform(post("/api/v1/orders")
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(requestWith(PaymentMethod.CASH, PaymentMode.ONLINE))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("O pagamento online só aceita PIX"));
    }

    @Test
    void createOrderReturns400WhenPaymentModeIsUnknown() throws Exception {
        String body = objectMapper.writeValueAsString(requestWith(PaymentMethod.PIX, PaymentMode.ONLINE))
                .replace("\"ONLINE\"", "\"TELEPATIA\"");

        mockMvc.perform(post("/api/v1/orders").contentType("application/json").content(body))
                .andExpect(status().isBadRequest());
    }

    private PublicOrderResponse samplePublicResponse() {
        return new PublicOrderResponse("PM-ABCDE", "Maria", "Feijoada", "Arroz", List.of(), List.of(),
                new BigDecimal("28.90"), LocalTime.of(19, 30), OrderType.TAKEAWAY, true, PaymentMethod.PIX,
                PaymentMode.AT_COUNTER, OrderStatus.RECEIVED);
    }

    @Test
    void getOrderReturns200WithOrderWhenFound() throws Exception {
        when(orderQueryService.getByOrderCode("PM-ABCDE")).thenReturn(samplePublicResponse());

        mockMvc.perform(get("/api/v1/orders/PM-ABCDE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orderCode").value("PM-ABCDE"))
                .andExpect(jsonPath("$.customerName").value("Maria"))
                .andExpect(jsonPath("$.status").value("RECEIVED"));
    }

    @Test
    void getOrderNeverExposesPhoneObservationOrInternalFields() throws Exception {
        when(orderQueryService.getByOrderCode("PM-ABCDE")).thenReturn(samplePublicResponse());

        mockMvc.perform(get("/api/v1/orders/PM-ABCDE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.phoneNumber").doesNotExist())
                .andExpect(jsonPath("$.observation").doesNotExist())
                .andExpect(jsonPath("$.id").doesNotExist())
                .andExpect(jsonPath("$.createdAt").doesNotExist())
                .andExpect(jsonPath("$.confirmedAt").doesNotExist())
                .andExpect(jsonPath("$.timerState").doesNotExist())
                .andExpect(jsonPath("$.mealPrice").doesNotExist());
    }

    @Test
    void getOrderReturns404WhenOrderCodeDoesNotExist() throws Exception {
        when(orderQueryService.getByOrderCode(eq("PM-ZZZZZ")))
                .thenThrow(new OrderNotFoundException("PM-ZZZZZ"));

        mockMvc.perform(get("/api/v1/orders/PM-ZZZZZ"))
                .andExpect(status().isNotFound());
    }

    @Test
    void sendReadyWhatsAppMessageReturns204WhenSuccessful() throws Exception {
        mockMvc.perform(post("/api/v1/orders/PM-ABCDE/whatsapp-ready-message"))
                .andExpect(status().isNoContent());

        verify(sendOrderReadyWhatsAppMessageUseCase).execute("PM-ABCDE", false, null);
    }

    @Test
    void sendReadyWhatsAppMessageReturns404WhenOrderCodeDoesNotExist() throws Exception {
        doThrow(new OrderNotFoundException("PM-ZZZZZ"))
                .when(sendOrderReadyWhatsAppMessageUseCase).execute("PM-ZZZZZ", false, null);

        mockMvc.perform(post("/api/v1/orders/PM-ZZZZZ/whatsapp-ready-message"))
                .andExpect(status().isNotFound());
    }

    private void givenUseCaseFails(RuntimeException failure) {
        doThrow(failure).when(sendOrderReadyWhatsAppMessageUseCase)
                .execute(org.mockito.ArgumentMatchers.eq("PM-ABCDE"), org.mockito.ArgumentMatchers.anyBoolean(),
                        org.mockito.ArgumentMatchers.any());
    }

    @Test
    void sendReadyWhatsAppMessagePassesTheExplicitResendConfirmationToTheUseCase() throws Exception {
        mockMvc.perform(post("/api/v1/orders/PM-ABCDE/whatsapp-ready-message").param("confirmResend", "true"))
                .andExpect(status().isNoContent());

        verify(sendOrderReadyWhatsAppMessageUseCase).execute("PM-ABCDE", true, null);
    }

    @Test
    void sendReadyWhatsAppMessageNeverConfirmsAResendByDefault() throws Exception {
        mockMvc.perform(post("/api/v1/orders/PM-ABCDE/whatsapp-ready-message").param("confirmResend", "false"))
                .andExpect(status().isNoContent());

        verify(sendOrderReadyWhatsAppMessageUseCase).execute("PM-ABCDE", false, null);
    }

    @Test
    void sendReadyWhatsAppMessageReturns422WhenOrderHasNoUsablePhone() throws Exception {
        givenUseCaseFails(new PhoneNumberNotAvailableException("PM-ABCDE"));

        mockMvc.perform(post("/api/v1/orders/PM-ABCDE/whatsapp-ready-message"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.status").value(422));
    }

    @Test
    void sendReadyWhatsAppMessageReturns409WhenOrderIsNotReady() throws Exception {
        givenUseCaseFails(new OrderNotReadyForNotificationException("PM-ABCDE"));

        mockMvc.perform(post("/api/v1/orders/PM-ABCDE/whatsapp-ready-message"))
                .andExpect(status().isConflict());
    }

    @Test
    void sendReadyWhatsAppMessageReturns409WhenAnotherSendIsInProgress() throws Exception {
        givenUseCaseFails(new ReadyNotificationConflictException("PM-ABCDE"));

        mockMvc.perform(post("/api/v1/orders/PM-ABCDE/whatsapp-ready-message"))
                .andExpect(status().isConflict());
    }

    @Test
    void sendReadyWhatsAppMessageReturns428AndExplainsTheConfirmationWhenAPreviousSendIsPossible() throws Exception {
        givenUseCaseFails(new ReadyNotificationConfirmationRequiredException("PM-ABCDE"));

        mockMvc.perform(post("/api/v1/orders/PM-ABCDE/whatsapp-ready-message"))
                .andExpect(status().is(428))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("confirmResend=true")));
    }

    @Test
    void conflictsThatNoConfirmationCanResolveStayAs409SoTheDashboardNeverAsksToConfirmThem() throws Exception {
        for (RuntimeException failure : List.<RuntimeException>of(
                new ReadyNotificationConflictException("PM-ABCDE"),
                new OrderNotReadyForNotificationException("PM-ABCDE"))) {
            org.mockito.Mockito.reset(sendOrderReadyWhatsAppMessageUseCase);
            givenUseCaseFails(failure);

            mockMvc.perform(post("/api/v1/orders/PM-ABCDE/whatsapp-ready-message"))
                    .andExpect(status().isConflict());
        }
    }

    @Test
    void sendReadyWhatsAppMessageReports500NotSuccessWhenTheAcceptedMessageCouldNotBeRecorded() throws Exception {
        givenUseCaseFails(new ReadyNotificationNotRecordedException("PM-ABCDE"));

        mockMvc.perform(post("/api/v1/orders/PM-ABCDE/whatsapp-ready-message"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("Não reenvie")));
    }

    @Test
    void sendReadyWhatsAppMessageReturns502WhenTheProviderRejectsTheMessage() throws Exception {
        givenUseCaseFails(new WhatsAppMessageRejectedException("131047"));

        mockMvc.perform(post("/api/v1/orders/PM-ABCDE/whatsapp-ready-message"))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("131047"))));
    }

    @Test
    void sendReadyWhatsAppMessageReturns503WhenWhatsAppIsDisabledInThisEnvironment() throws Exception {
        givenUseCaseFails(new WhatsAppDisabledException());

        mockMvc.perform(post("/api/v1/orders/PM-ABCDE/whatsapp-ready-message"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("desativado")));
    }

    @Test
    void sendReadyWhatsAppMessageReturns504WhenTheProviderTimesOut() throws Exception {
        givenUseCaseFails(new WhatsAppResultUnknownException("TIMEOUT", true));

        mockMvc.perform(post("/api/v1/orders/PM-ABCDE/whatsapp-ready-message"))
                .andExpect(status().isGatewayTimeout());
    }

    @Test
    void sendReadyWhatsAppMessageReturns502WhenTheResultIsUnknown() throws Exception {
        givenUseCaseFails(new WhatsAppResultUnknownException("HTTP_503", false));

        mockMvc.perform(post("/api/v1/orders/PM-ABCDE/whatsapp-ready-message"))
                .andExpect(status().isBadGateway());
    }

    @Test
    void whatsAppBusinessFailuresNeverUseTheStatusesTheDashboardTreatsAsAuthenticationErrors() throws Exception {
        // o Kitchen Dashboard trata 401/403 como sessão expirada/sem permissão; erros de negócio não podem usá-los
        for (RuntimeException failure : List.<RuntimeException>of(
                new PhoneNumberNotAvailableException("PM-ABCDE"),
                new OrderNotReadyForNotificationException("PM-ABCDE"),
                new ReadyNotificationConflictException("PM-ABCDE"),
                new ReadyNotificationConfirmationRequiredException("PM-ABCDE"),
                new ReadyNotificationNotRecordedException("PM-ABCDE"),
                new WhatsAppMessageRejectedException("190"),
                new WhatsAppResultUnknownException("TIMEOUT", true))) {
            org.mockito.Mockito.reset(sendOrderReadyWhatsAppMessageUseCase);
            givenUseCaseFails(failure);

            int status = mockMvc.perform(post("/api/v1/orders/PM-ABCDE/whatsapp-ready-message"))
                    .andReturn().getResponse().getStatus();

            org.assertj.core.api.Assertions.assertThat(status).isNotIn(401, 403, 204);
        }
    }

    @Test
    void theIdempotencyKeyHeaderIsForwardedToTheUseCase() throws Exception {
        when(createOrderUseCase.execute(any(), org.mockito.ArgumentMatchers.eq("5f0c2a52-9a41-4c6e-8f2b-3d1e7a9b0c11")))
                .thenReturn(sampleResponse());

        mockMvc.perform(post("/api/v1/orders").contentType("application/json")
                        .header("Idempotency-Key", "5f0c2a52-9a41-4c6e-8f2b-3d1e7a9b0c11")
                        .content(CONSENT_ORDER_JSON + "}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.orderCode").value("PM-ABCDE"));

        verify(createOrderUseCase, org.mockito.Mockito.never()).execute(any());
    }

    @Test
    void aMalformedIdempotencyKeyAnswers400AndARepeatedKeyWithAnotherOrderAnswers409() throws Exception {
        when(createOrderUseCase.execute(any(), org.mockito.ArgumentMatchers.eq("curta")))
                .thenThrow(com.pedacinhodemaria.shared.exception.OrderIdempotencyException.malformedKey());
        when(createOrderUseCase.execute(any(), org.mockito.ArgumentMatchers.eq("chave-ja-usada-0123456789")))
                .thenThrow(com.pedacinhodemaria.shared.exception.OrderIdempotencyException.keyReusedWithAnotherOrder());

        mockMvc.perform(post("/api/v1/orders").contentType("application/json").header("Idempotency-Key", "curta")
                        .content(CONSENT_ORDER_JSON + "}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/v1/orders").contentType("application/json")
                        .header("Idempotency-Key", "chave-ja-usada-0123456789").content(CONSENT_ORDER_JSON + "}"))
                .andExpect(status().isConflict());
    }
}
