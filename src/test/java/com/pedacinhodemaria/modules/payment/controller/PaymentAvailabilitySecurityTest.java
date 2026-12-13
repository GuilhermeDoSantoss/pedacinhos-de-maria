package com.pedacinhodemaria.modules.payment.controller;

import com.pedacinhodemaria.config.SecurityConfig;
import com.pedacinhodemaria.modules.auth.security.JwtAuthenticationFilter;
import com.pedacinhodemaria.modules.auth.security.JwtService;
import com.pedacinhodemaria.modules.payment.service.OnlinePaymentAvailability;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.Mockito.when;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Cadeia de segurança real: a consulta é pública e somente leitura; qualquer outro acesso continua negado. */
@WebMvcTest(controllers = PaymentAvailabilityController.class)
@Import({SecurityConfig.class, JwtAuthenticationFilter.class, JwtService.class})
@ActiveProfiles("test")
class PaymentAvailabilitySecurityTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private OnlinePaymentAvailability availability;

    @Test
    void getWithoutJwtReportsUnavailableAndExposesNothingElse() throws Exception {
        when(availability.isAvailable()).thenReturn(false);

        mockMvc.perform(get("/api/v1/payments/availability"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.onlineAvailable").value(false))
                .andExpect(jsonPath("$.mode").doesNotExist())
                .andExpect(jsonPath("$.provider").doesNotExist());
    }

    @Test
    void theAnswerIsNeverStoredByCachesOrIntermediaries() throws Exception {
        when(availability.isAvailable()).thenReturn(true);

        mockMvc.perform(get("/api/v1/payments/availability"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(header().string("Cache-Control", not(containsString("public"))))
                .andExpect(header().string("Cache-Control", not(containsString("max-age=15"))));
    }

    @Test
    void getReportsAvailableWhenThePolicyAllows() throws Exception {
        when(availability.isAvailable()).thenReturn(true);

        mockMvc.perform(get("/api/v1/payments/availability"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.onlineAvailable").value(true));
    }

    @Test
    void otherVerbsAndSiblingPathsStayDenied() throws Exception {
        mockMvc.perform(post("/api/v1/payments/availability")).andExpect(status().is4xxClientError());
        mockMvc.perform(get("/api/v1/payments/anything")).andExpect(status().is4xxClientError());
    }
}
