package com.pedacinhodemaria.modules.order.webhook;

import com.pedacinhodemaria.modules.order.webhook.WhatsAppWebhookService.Outcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Contrato HTTP do webhook (MockMvc standalone, sem segurança e sem o filtro). */
@ExtendWith(MockitoExtension.class)
class WhatsAppWebhookControllerTest {

    private static final byte[] BODY = "{\"object\":\"whatsapp_business_account\"}".getBytes();

    @Mock private WhatsAppWebhookService service;

    private MockMvc mockMvc(String secret, String token) {
        return MockMvcBuilders.standaloneSetup(new WhatsAppWebhookController(
                new WhatsAppWebhookSettings(secret, token, WhatsAppWebhookSettings.DEFAULT_MAX_BODY_BYTES), service)).build();
    }

    private MockMvc mockMvc() {
        return mockMvc("segredo-do-app", "token-de-verificacao");
    }

    @Test
    void theHandshakeEchoesTheChallengeAsPlainText() throws Exception {
        mockMvc().perform(get("/webhooks/whatsapp").param("hub.mode", "subscribe")
                        .param("hub.verify_token", "token-de-verificacao").param("hub.challenge", "1158201444"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_PLAIN))
                .andExpect(content().string("1158201444"));
    }

    @Test
    void aWrongTokenAWrongModeOrMissingParametersAreForbiddenWithoutEchoingAnything() throws Exception {
        MockMvc mvc = mockMvc();
        mvc.perform(get("/webhooks/whatsapp").param("hub.mode", "subscribe").param("hub.verify_token", "errado").param("hub.challenge", "123"))
                .andExpect(status().isForbidden()).andExpect(content().string(""));
        mvc.perform(get("/webhooks/whatsapp").param("hub.mode", "unsubscribe").param("hub.verify_token", "token-de-verificacao").param("hub.challenge", "123"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/webhooks/whatsapp").param("hub.mode", "subscribe").param("hub.challenge", "123")).andExpect(status().isForbidden());
        mvc.perform(get("/webhooks/whatsapp").param("hub.mode", "subscribe").param("hub.verify_token", "token-de-verificacao")).andExpect(status().isForbidden());
        mvc.perform(get("/webhooks/whatsapp")).andExpect(status().isForbidden());
    }

    @Test
    void withoutAVerifyTokenConfiguredTheHandshakeIsUnavailable() throws Exception {
        mockMvc("segredo-do-app", "").perform(get("/webhooks/whatsapp").param("hub.mode", "subscribe")
                        .param("hub.verify_token", "").param("hub.challenge", "123"))
                .andExpect(status().isServiceUnavailable());
    }

    @Test
    void anAuthenticatedPostIsProcessedAndAcknowledged() throws Exception {
        when(service.process(any())).thenReturn(Outcome.OK);

        mockMvc().perform(post("/webhooks/whatsapp").requestAttr(WhatsAppWebhookFilter.VERIFIED_ATTRIBUTE, Boolean.TRUE)
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isOk());

        verify(service).process(BODY);
    }

    @Test
    void thePostMapsTheServiceOutcomeToTheRetryPolicy() throws Exception {
        when(service.process(any())).thenReturn(Outcome.BAD_REQUEST, Outcome.RETRY_LATER);
        MockMvc mvc = mockMvc();

        mvc.perform(post("/webhooks/whatsapp").requestAttr(WhatsAppWebhookFilter.VERIFIED_ATTRIBUTE, Boolean.TRUE)
                .contentType(MediaType.APPLICATION_JSON).content("x")).andExpect(status().isBadRequest());
        mvc.perform(post("/webhooks/whatsapp").requestAttr(WhatsAppWebhookFilter.VERIFIED_ATTRIBUTE, Boolean.TRUE)
                .contentType(MediaType.APPLICATION_JSON).content(BODY)).andExpect(status().isServiceUnavailable());
    }

    @Test
    void aPostThatDidNotPassThroughTheSignatureFilterIsNeverProcessed() throws Exception {
        MockMvc mvc = mockMvc();

        mvc.perform(post("/webhooks/whatsapp").contentType(MediaType.APPLICATION_JSON).content(BODY)).andExpect(status().isForbidden());
        mvc.perform(post("/webhooks/whatsapp").requestAttr(WhatsAppWebhookFilter.VERIFIED_ATTRIBUTE, "true")
                .contentType(MediaType.APPLICATION_JSON).content(BODY)).andExpect(status().isForbidden());

        verifyNoInteractions(service);
    }
}
