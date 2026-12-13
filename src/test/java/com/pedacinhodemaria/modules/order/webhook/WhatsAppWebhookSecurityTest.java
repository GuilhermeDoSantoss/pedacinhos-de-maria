package com.pedacinhodemaria.modules.order.webhook;

import com.pedacinhodemaria.config.SecurityConfig;
import com.pedacinhodemaria.modules.auth.security.JwtAuthenticationFilter;
import com.pedacinhodemaria.modules.auth.security.JwtService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * A exceção de segurança do webhook é mínima: só GET e POST em /webhooks/whatsapp, sem JWT. Aqui, com o SecurityConfig
 * real, provamos que essa é a ÚNICA abertura nova, que o POST sem a marca do filtro de assinatura nunca é processado e
 * que as demais rotas continuam protegidas.
 */
@WebMvcTest(controllers = WhatsAppWebhookController.class)
@Import({SecurityConfig.class, JwtAuthenticationFilter.class, JwtService.class, WhatsAppWebhookSecurityTest.Settings.class})
@ActiveProfiles("test")
class WhatsAppWebhookSecurityTest {

    @TestConfiguration
    static class Settings {
        @Bean
        WhatsAppWebhookSettings whatsAppWebhookSettings() {
            return new WhatsAppWebhookSettings("segredo-do-app", "token-de-verificacao", WhatsAppWebhookSettings.DEFAULT_MAX_BODY_BYTES);
        }
    }

    @Autowired private MockMvc mockMvc;

    @MockBean private WhatsAppWebhookService service;

    @Test
    void theHandshakeWorksWithoutJwt() throws Exception {
        mockMvc.perform(get("/webhooks/whatsapp").param("hub.mode", "subscribe")
                        .param("hub.verify_token", "token-de-verificacao").param("hub.challenge", "987654"))
                .andExpect(status().isOk())
                .andExpect(content().string("987654"));
    }

    @Test
    void aWrongHandshakeTokenIsRejectedByTheControllerNotByJwt() throws Exception {
        mockMvc.perform(get("/webhooks/whatsapp").param("hub.mode", "subscribe")
                        .param("hub.verify_token", "errado").param("hub.challenge", "987654"))
                .andExpect(status().isForbidden());
    }

    @Test
    void aPostWithoutJwtButWithoutTheSignatureMarkReachesTheControllerAndIsRefusedWithoutProcessing() throws Exception {
        mockMvc.perform(post("/webhooks/whatsapp").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());

        verifyNoInteractions(service);
    }

    @Test
    void aPostMarkedAsVerifiedByTheFilterIsProcessedWithoutJwt() throws Exception {
        when(service.process(any())).thenReturn(WhatsAppWebhookService.Outcome.OK);

        mockMvc.perform(post("/webhooks/whatsapp").requestAttr(WhatsAppWebhookFilter.VERIFIED_ATTRIBUTE, Boolean.TRUE)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk());

        verify(service).process(any());
    }

    @Test
    void otherMethodsOnTheWebhookPathStayClosed() throws Exception {
        assertThat(mockMvc.perform(put("/webhooks/whatsapp")).andReturn().getResponse().getStatus()).isIn(401, 403);
        assertThat(mockMvc.perform(delete("/webhooks/whatsapp")).andReturn().getResponse().getStatus()).isIn(401, 403);
        verifyNoInteractions(service);
    }

    @Test
    void otherPathsUnderTheWebhookPrefixAndTrailingSlashStayClosed() throws Exception {
        for (String path : new String[]{"/webhooks/whatsapp/", "/webhooks/whatsapp/extra", "/webhooks", "/webhooks/other"}) {
            assertThat(mockMvc.perform(get(path)).andReturn().getResponse().getStatus()).as("GET " + path).isBetween(400, 499);
            assertThat(mockMvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content("{}")).andReturn().getResponse().getStatus())
                    .as("POST " + path).isBetween(400, 499);
        }
        verifyNoInteractions(service);
    }

    @Test
    void protectedRoutesRemainProtected() throws Exception {
        mockMvc.perform(get("/api/v1/kitchen/orders")).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/orders/PM-ABCDE/whatsapp-ready-message")).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/orders/PM-ABCDE/whatsapp-opt-out")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/admin/users")).andExpect(status().is4xxClientError());
    }
}
