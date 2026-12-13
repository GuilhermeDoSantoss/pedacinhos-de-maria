package com.pedacinhodemaria.modules.order.webhook;

import com.pedacinhodemaria.config.SecurityConfig;
import com.pedacinhodemaria.modules.auth.security.JwtAuthenticationFilter;
import com.pedacinhodemaria.modules.auth.security.JwtService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Sem segredo do app e sem verify token (estado padrão), o webhook fica fechado e nada é processado. */
@WebMvcTest(controllers = WhatsAppWebhookController.class)
@Import({SecurityConfig.class, JwtAuthenticationFilter.class, JwtService.class, WhatsAppWebhookConfig.class})
@ActiveProfiles("test")
@TestPropertySource(properties = {"app.whatsapp.app-secret=", "app.whatsapp.webhook-verify-token="})
class WhatsAppWebhookNotConfiguredIntegrationTest {

    @Autowired private MockMvc mockMvc;

    @MockBean private WhatsAppWebhookService service;

    @Test
    void withoutTheSecretsEveryRequestIsAnsweredWithServiceUnavailableAndNothingIsProcessed() throws Exception {
        mockMvc.perform(post("/webhooks/whatsapp").contentType(MediaType.APPLICATION_JSON)
                        .header("X-Hub-Signature-256", "sha256=" + "0".repeat(64)).content("{}"))
                .andExpect(status().isServiceUnavailable());
        mockMvc.perform(get("/webhooks/whatsapp").param("hub.mode", "subscribe")
                        .param("hub.verify_token", "").param("hub.challenge", "1"))
                .andExpect(status().isServiceUnavailable());

        verifyNoInteractions(service);
    }
}
