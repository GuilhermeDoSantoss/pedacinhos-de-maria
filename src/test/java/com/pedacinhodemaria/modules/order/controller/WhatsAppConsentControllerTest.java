package com.pedacinhodemaria.modules.order.controller;

import com.pedacinhodemaria.modules.order.service.RevokeWhatsAppConsentUseCase;
import com.pedacinhodemaria.shared.exception.GlobalExceptionHandler;
import com.pedacinhodemaria.shared.exception.OrderNotFoundException;
import com.pedacinhodemaria.shared.exception.PhoneNumberNotAvailableException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Contrato HTTP da revogação registrada pela equipe (MockMvc standalone, sem segurança). */
@ExtendWith(MockitoExtension.class)
class WhatsAppConsentControllerTest {

    @Mock private RevokeWhatsAppConsentUseCase revokeUseCase;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new WhatsAppConsentController(revokeUseCase))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void recordsTheRevocationAndReturns204() throws Exception {
        mockMvc.perform(post("/api/v1/orders/PM-ABCDE/whatsapp-opt-out")).andExpect(status().isNoContent());

        verify(revokeUseCase).execute("PM-ABCDE", null);
    }

    @Test
    void anUnknownOrderIs404() throws Exception {
        doThrow(new OrderNotFoundException("PM-ZZZZZ")).when(revokeUseCase).execute("PM-ZZZZZ", null);

        mockMvc.perform(post("/api/v1/orders/PM-ZZZZZ/whatsapp-opt-out"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));
    }

    @Test
    void anOrderWithoutAUsablePhoneIs422() throws Exception {
        doThrow(new PhoneNumberNotAvailableException("PM-ABCDE")).when(revokeUseCase).execute("PM-ABCDE", null);

        mockMvc.perform(post("/api/v1/orders/PM-ABCDE/whatsapp-opt-out")).andExpect(status().isUnprocessableEntity());
    }
}
