package com.pedacinhodemaria.modules.order.webhook;

import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class WhatsAppWebhookFilterTest {

    private static final String SECRET = "segredo-do-app-de-teste";
    private static final byte[] BODY = "{\"object\":\"whatsapp_business_account\",\"entry\":[]}".getBytes(StandardCharsets.UTF_8);

    private final AtomicReference<HttpServletRequest> passed = new AtomicReference<>();
    private final FilterChain chain = (request, response) -> passed.set((HttpServletRequest) request);

    private static WhatsAppWebhookFilter filter(String secret) {
        return new WhatsAppWebhookFilter(new WhatsAppWebhookSettings(secret, "token-de-verificacao", 2_048));
    }

    private static String sign(byte[] body) {
        StringBuilder hex = new StringBuilder("sha256=");
        for (byte b : WhatsAppWebhookSignatureVerifier.hmac(SECRET.getBytes(StandardCharsets.UTF_8), body)) {
            hex.append(String.format("%02x", b));
        }
        return hex.toString();
    }

    private static MockHttpServletRequest post(byte[] body, String signature) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/webhooks/whatsapp");
        request.setContent(body);
        request.setContentType("application/json");
        if (signature != null) {
            request.addHeader("X-Hub-Signature-256", signature);
        }
        return request;
    }

    @Test
    void aValidSignatureLetsTheRequestThroughWithTheSameBytesAndTheVerifiedMark() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter(SECRET).doFilter(post(BODY, sign(BODY)), response, chain);

        assertThat(passed.get()).isNotNull();
        assertThat(passed.get().getAttribute(WhatsAppWebhookFilter.VERIFIED_ATTRIBUTE)).isEqualTo(Boolean.TRUE);
        assertThat(passed.get().getInputStream().readAllBytes()).isEqualTo(BODY);
        assertThat(passed.get().getContentLengthLong()).isEqualTo(BODY.length);
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    void theBodyStaysReadableByTheRestOfTheChainThroughAReader() throws Exception {
        filter(SECRET).doFilter(post(BODY, sign(BODY)), new MockHttpServletResponse(), chain);

        assertThat(passed.get().getReader().readLine()).isEqualTo(new String(BODY, StandardCharsets.UTF_8));
    }

    @Test
    void anIncorrectOrMissingSignatureIsForbiddenAndNeverReachesTheChain() throws Exception {
        for (String signature : new String[]{null, "", "sha256=abc", sign("outro".getBytes(StandardCharsets.UTF_8)), "sha256=" + "0".repeat(64)}) {
            MockHttpServletResponse response = new MockHttpServletResponse();
            passed.set(null);

            filter(SECRET).doFilter(post(BODY, signature), response, chain);

            assertThat(response.getStatus()).as("assinatura: " + signature).isEqualTo(403);
            assertThat(passed.get()).isNull();
            assertThat(response.getContentAsString()).doesNotContain(SECRET).doesNotContain("object").contains("\"status\":403");
        }
    }

    @Test
    void aTamperedBodyIsForbidden() throws Exception {
        byte[] tampered = BODY.clone();
        tampered[3] ^= 1;
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter(SECRET).doFilter(post(tampered, sign(BODY)), response, chain);

        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(passed.get()).isNull();
    }

    @Test
    void withoutTheAppSecretTheWebhookIsClosedWith503() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter("").doFilter(post(BODY, sign(BODY)), response, chain);

        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(passed.get()).isNull();
    }

    @Test
    void aBodyAboveTheLimitIsRefusedWith413() throws Exception {
        byte[] big = new byte[2_049];
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter(SECRET).doFilter(post(big, sign(big)), response, chain);

        assertThat(response.getStatus()).isEqualTo(413);
        assertThat(passed.get()).isNull();
    }

    @Test
    void theHandshakeGetAndOtherMethodsPassThroughUntouchedForTheirOwnProtections() throws Exception {
        for (String method : new String[]{"GET", "PUT", "DELETE", "OPTIONS"}) {
            passed.set(null);
            MockHttpServletRequest request = new MockHttpServletRequest(method, "/webhooks/whatsapp");

            filter(SECRET).doFilter(request, new MockHttpServletResponse(), chain);

            assertThat(passed.get()).as(method).isSameAs(request);
            assertThat(request.getAttribute(WhatsAppWebhookFilter.VERIFIED_ATTRIBUTE)).as(method).isNull();
        }
    }
}
