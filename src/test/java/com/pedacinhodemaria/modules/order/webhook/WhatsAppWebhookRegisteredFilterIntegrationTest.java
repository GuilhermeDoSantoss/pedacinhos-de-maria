package com.pedacinhodemaria.modules.order.webhook;

import com.pedacinhodemaria.config.SecurityConfig;
import com.pedacinhodemaria.modules.auth.security.JwtAuthenticationFilter;
import com.pedacinhodemaria.modules.auth.security.JwtService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.security.SecurityProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * O webhook com a configuração REAL (WhatsAppWebhookConfig registra o filtro de assinatura) e o SecurityConfig real: as
 * requisições atravessam o filtro de verdade, sem simular a marca de verificação. Prova que só a assinatura correta
 * sobre os bytes exatos chega ao serviço, que cada falha tem o status esperado pela Meta (não-200 provoca reentrega) e
 * que o handshake não depende de JWT nem de assinatura.
 */
@WebMvcTest(controllers = WhatsAppWebhookController.class)
@Import({SecurityConfig.class, JwtAuthenticationFilter.class, JwtService.class, WhatsAppWebhookConfig.class})
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "app.whatsapp.app-secret=segredo-do-app-de-teste",
        "app.whatsapp.webhook-verify-token=token-de-verificacao",
        "app.whatsapp.webhook-max-body-bytes=1024"
})
class WhatsAppWebhookRegisteredFilterIntegrationTest {

    private static final String SECRET = "segredo-do-app-de-teste";
    private static final String BODY = "{\"object\":\"whatsapp_business_account\",\"entry\":[{\"id\":\"1\",\"changes\":[]}]}";

    @Autowired private MockMvc mockMvc;
    @Autowired private FilterRegistrationBean<WhatsAppWebhookFilter> registration;

    @MockBean private WhatsAppWebhookService service;

    private static String sign(String body) {
        StringBuilder hex = new StringBuilder("sha256=");
        for (byte b : WhatsAppWebhookSignatureVerifier.hmac(SECRET.getBytes(StandardCharsets.UTF_8), body.getBytes(StandardCharsets.UTF_8))) {
            hex.append(String.format("%02x", b));
        }
        return hex.toString();
    }

    private static MockHttpServletRequestBuilder signedPost(String body) {
        return post("/webhooks/whatsapp").contentType(MediaType.APPLICATION_JSON)
                .header("X-Hub-Signature-256", sign(body)).content(body);
    }

    /** Status da resposta; uma exceção não tratada equivale a 500 (a Meta recebe não-200 e reentrega). */
    private int statusOf(MockHttpServletRequestBuilder request) {
        try {
            return mockMvc.perform(request).andReturn().getResponse().getStatus();
        } catch (Exception ex) {
            return 500;
        }
    }

    // ---------- registro real do filtro ----------

    @Test
    void theFilterIsRegisteredOnlyForTheWebhookPathAndBeforeSpringSecurity() {
        assertThat(registration.isEnabled()).isTrue();
        assertThat(registration.getUrlPatterns()).containsExactly("/webhooks/whatsapp");
        assertThat(registration.getOrder()).isEqualTo(Ordered.HIGHEST_PRECEDENCE + 2);
        assertThat(registration.getOrder()).isLessThan(SecurityProperties.DEFAULT_FILTER_ORDER);
    }

    // ---------- POST: só a assinatura correta chega ao serviço ----------

    @Test
    void aValidSignatureReachesTheServiceWithTheExactBytesAndIsAcknowledged() throws Exception {
        when(service.process(any())).thenReturn(WhatsAppWebhookService.Outcome.OK);

        mockMvc.perform(signedPost(BODY)).andExpect(status().isOk());

        ArgumentCaptor<byte[]> body = ArgumentCaptor.forClass(byte[].class);
        verify(service).process(body.capture());
        assertThat(body.getValue()).isEqualTo(BODY.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void aPostWithoutSignatureIsRefusedAndNeverProcessed() throws Exception {
        mockMvc.perform(post("/webhooks/whatsapp").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isForbidden());

        verifyNoInteractions(service);
    }

    @Test
    void aTamperedBodyOrAWrongSecretOrAMalformedHeaderIsRefusedAndNeverProcessed() throws Exception {
        String tampered = BODY.replace("\"id\":\"1\"", "\"id\":\"2\"");
        mockMvc.perform(post("/webhooks/whatsapp").contentType(MediaType.APPLICATION_JSON)
                        .header("X-Hub-Signature-256", sign(BODY)).content(tampered))
                .andExpect(status().isForbidden());

        for (String header : new String[]{"", "sha256=", "sha256=zz", "sha1=" + sign(BODY).substring(7),
                sign(BODY).substring(7), sign(BODY).toUpperCase(), sign(BODY) + "00"}) {
            assertThat(statusOf(post("/webhooks/whatsapp").contentType(MediaType.APPLICATION_JSON)
                    .header("X-Hub-Signature-256", header).content(BODY))).as("cabeçalho: " + header).isEqualTo(403);
        }
        verifyNoInteractions(service);
    }

    @Test
    void aBodyAboveTheConfiguredLimitIsRefusedBeforeBeingProcessedEvenWithAValidSignature() throws Exception {
        String big = "{\"pad\":\"" + "x".repeat(2_000) + "\"}";

        mockMvc.perform(signedPost(big)).andExpect(status().isPayloadTooLarge());

        verifyNoInteractions(service);
    }

    @Test
    void anInvalidBearerTokenDoesNotChangeTheOutcomeOfAValidlySignedPost() throws Exception {
        when(service.process(any())).thenReturn(WhatsAppWebhookService.Outcome.OK);

        mockMvc.perform(signedPost(BODY).header("Authorization", "Bearer token-invalido")).andExpect(status().isOk());

        verify(service).process(any());
    }

    // ---------- política de resposta para a reentrega da Meta ----------

    @Test
    void theHttpStatusFollowsTheServiceOutcomeSoTheProviderRedeliversWhatWasNotStored() throws Exception {
        when(service.process(any())).thenReturn(WhatsAppWebhookService.Outcome.RETRY_LATER);
        assertThat(statusOf(signedPost(BODY))).as("falha de persistência").isEqualTo(503);

        when(service.process(any())).thenReturn(WhatsAppWebhookService.Outcome.BAD_REQUEST);
        assertThat(statusOf(signedPost(BODY))).as("corpo que nunca será aceito").isEqualTo(400);

        when(service.process(any())).thenReturn(WhatsAppWebhookService.Outcome.OK);
        assertThat(statusOf(signedPost(BODY))).isEqualTo(200);
    }

    @Test
    void anUnexpectedFailureInTheServiceIsNeverAcknowledgedWith200() {
        when(service.process(any())).thenThrow(new IllegalStateException("mongo indisponível"));

        assertThat(statusOf(signedPost(BODY))).isGreaterThanOrEqualTo(500);
    }

    @Test
    void theSameSignedEventDeliveredTwiceIsHandedToTheIdempotentServiceBothTimes() throws Exception {
        when(service.process(any())).thenReturn(WhatsAppWebhookService.Outcome.OK);

        mockMvc.perform(signedPost(BODY)).andExpect(status().isOk());
        mockMvc.perform(signedPost(BODY)).andExpect(status().isOk());

        verify(service, times(2)).process(any());
    }

    // ---------- GET: handshake ----------

    @Test
    void theHandshakeEchoesTheChallengeWithoutJwtOrSignature() throws Exception {
        mockMvc.perform(get("/webhooks/whatsapp").param("hub.mode", "subscribe")
                        .param("hub.verify_token", "token-de-verificacao").param("hub.challenge", "abc-123_9"))
                .andExpect(status().isOk())
                .andExpect(content().string("abc-123_9"));

        verify(service, never()).process(any());
    }

    @Test
    void aWrongOrIncompleteHandshakeIsRefused() {
        assertThat(statusOf(get("/webhooks/whatsapp").param("hub.mode", "subscribe")
                .param("hub.verify_token", "errado").param("hub.challenge", "1"))).isEqualTo(403);
        assertThat(statusOf(get("/webhooks/whatsapp").param("hub.mode", "unsubscribe")
                .param("hub.verify_token", "token-de-verificacao").param("hub.challenge", "1"))).isEqualTo(403);
        assertThat(statusOf(get("/webhooks/whatsapp").param("hub.mode", "subscribe")
                .param("hub.verify_token", "token-de-verificacao").param("hub.challenge", "<script>"))).isEqualTo(403);
        assertThat(statusOf(get("/webhooks/whatsapp"))).isEqualTo(403);
    }

    // ---------- o filtro não vaza para outros caminhos ----------

    @Test
    void otherPathsAreNotOpenedByTheWebhookRegistration() {
        assertThat(statusOf(signedPost(BODY).with(request -> {
            request.setRequestURI("/webhooks/whatsapp/extra");
            return request;
        }))).isBetween(400, 499);
        verifyNoInteractions(service);
    }
}
