package com.pedacinhodemaria.modules.payment.controller;

import com.pedacinhodemaria.modules.order.domain.PaymentMethod;
import com.pedacinhodemaria.modules.payment.domain.PaymentStatus;
import com.pedacinhodemaria.modules.payment.dto.PaymentResponse;
import com.pedacinhodemaria.modules.payment.service.CreatePaymentUseCase;
import com.pedacinhodemaria.modules.payment.service.GetPaymentUseCase;
import com.pedacinhodemaria.shared.exception.GlobalExceptionHandler;
import com.pedacinhodemaria.shared.exception.OrderNotFoundException;
import com.pedacinhodemaria.shared.exception.PaymentNotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.Instant;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * MockMvc standalone (não @WebMvcTest), mesmo padrão de OrderControllerTest
 * — não precisa de teste de segurança dedicado porque este endpoint é
 * público e já cai sob a regra existente de /api/v1/orders/** no
 * SecurityConfig (ver nota em PaymentController — nenhuma alteração de
 * segurança foi feita nesta fase).
 */
@ExtendWith(MockitoExtension.class)
class PaymentControllerTest {

    @Mock private CreatePaymentUseCase createPaymentUseCase;
    @Mock private GetPaymentUseCase getPaymentUseCase;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        PaymentController controller = new PaymentController(createPaymentUseCase, getPaymentUseCase);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    private PaymentResponse sampleResponse() {
        return new PaymentResponse("uuid-1", "PM-ABCDE", PaymentMethod.PIX, new BigDecimal("30.90"),
                PaymentStatus.PENDING, "qr-code", "copy-paste", false,
                Instant.now().plusSeconds(1800), Instant.now());
    }

    @Test
    void createPaymentReturns201WithBody() throws Exception {
        when(createPaymentUseCase.execute("PM-ABCDE")).thenReturn(sampleResponse());

        mockMvc.perform(post("/api/v1/orders/PM-ABCDE/payment"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.paymentId").value("uuid-1"))
                .andExpect(jsonPath("$.status").value("PENDING"));
    }

    @Test
    void createPaymentReturns404WhenOrderDoesNotExist() throws Exception {
        when(createPaymentUseCase.execute("PM-ZZZZZ")).thenThrow(new OrderNotFoundException("PM-ZZZZZ"));

        mockMvc.perform(post("/api/v1/orders/PM-ZZZZZ/payment"))
                .andExpect(status().isNotFound());
    }

    @Test
    void getPaymentReturns200WithLatestAttempt() throws Exception {
        when(getPaymentUseCase.getLatestByOrderCode("PM-ABCDE")).thenReturn(sampleResponse());

        mockMvc.perform(get("/api/v1/orders/PM-ABCDE/payment"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orderCode").value("PM-ABCDE"));
    }

    @Test
    void getPaymentReturns404WhenNoPaymentExistsForOrder() throws Exception {
        when(getPaymentUseCase.getLatestByOrderCode(eq("PM-ZZZZZ")))
                .thenThrow(new PaymentNotFoundException("PM-ZZZZZ"));

        mockMvc.perform(get("/api/v1/orders/PM-ZZZZZ/payment"))
                .andExpect(status().isNotFound());
    }
}
