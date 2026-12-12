package com.pedacinhodemaria.modules.payment.gateway;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;

import static com.pedacinhodemaria.modules.payment.gateway.CheckoutProFixtures.PAYMENT_ID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/** Como o adapter trata respostas de criação que chegam com 2xx mas não servem. */
class MercadoPagoResponseHandlingTest {

    private static final String BASE_URL = "https://api.mercadopago.com";

    private MockRestServiceServer mockServer;
    private MercadoPagoPaymentGateway gateway;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        mockServer = MockRestServiceServer.bindTo(builder).build();
        gateway = CheckoutProFixtures.gateway(builder, BASE_URL, "test-access-token");
    }

    private Map<String, Object> created(String field, Object value) {
        Map<String, Object> order = CheckoutProFixtures.created();
        order.put(field, value);
        return order;
    }

    @Test
    void emptyBodyIsAnInvalidResponse() {
        respondWith(withSuccess());
        assertInvalidResponse();
    }

    @Test
    void nonJsonBodyIsAnInvalidResponse() {
        respondWith(withSuccess("isto nao e json", MediaType.APPLICATION_JSON));
        assertInvalidResponse();
    }

    @Test
    void anOrderWithoutIdIsInvalid() {
        respondJson(created("id", null));
        assertInvalidResponse();
    }

    @Test
    void anOrderWithoutCheckoutUrlIsInvalid() {
        respondJson(created("checkout_url", null));
        assertInvalidResponse();
    }

    @Test
    void aCheckoutUrlOutsideTheProviderDomainOrWithoutHttpsIsInvalid() {
        String[] untrusted = {
                "http://www.mercadopago.com.br/checkout/v1/redirect?pref_id=1",
                "https://mercadopago.com.br.evil.example/checkout",
                "https://evil.example/checkout?host=mercadopago.com.br",
                "https://user:senha@www.mercadopago.com.br/checkout",
                "https://www.mercadopago.com.br:8443/checkout",
                "javascript:alert(1)",
                "//www.mercadopago.com.br/checkout",
                "nao e url",
        };
        for (String url : untrusted) {
            mockServer.reset();
            respondJson(created("checkout_url", url));
            assertInvalidResponse();
        }
    }

    @Test
    void theProviderDomainsAreAccepted() {
        String[] trusted = {
                "https://www.mercadopago.com.br/checkout/v1/redirect?pref_id=1",
                "https://mercadopago.com.br/checkout",
                "https://www.mercadopago.com/checkout/v1/redirect?pref_id=1",
        };
        for (String url : trusted) {
            mockServer.reset();
            respondJson(created("checkout_url", url));
            assertThat(gateway.createPayment(new PaymentGatewayRequest(PAYMENT_ID, new BigDecimal("30.90"))).checkoutUrl())
                    .isEqualTo(url);
        }
    }

    @Test
    void anExternalReferenceThatIsNotOursIsInvalid() {
        respondJson(created("external_reference", "outro-pagamento"));
        assertInvalidResponse();
        mockServer.reset();
        respondJson(created("external_reference", null));
        assertInvalidResponse();
    }

    @Test
    void aTotalAmountDifferentFromTheRequestedOneIsInvalid() {
        respondJson(created("total_amount", "31.90"));
        assertInvalidResponse();
        mockServer.reset();
        respondJson(created("total_amount", null));
        assertInvalidResponse();
        mockServer.reset();
        respondJson(created("total_amount", "dez"));
        assertInvalidResponse();
    }

    @Test
    void aCurrencyOtherThanBrlIsInvalidButAnAbsentOneIsTolerated() {
        respondJson(created("currency", "USD"));
        assertInvalidResponse();
        mockServer.reset();
        respondJson(created("currency", null));
        assertThat(gateway.createPayment(new PaymentGatewayRequest(PAYMENT_ID, new BigDecimal("30.90"))).checkoutUrl())
                .isEqualTo(CheckoutProFixtures.CHECKOUT_URL);
    }

    @Test
    void withoutCreatedDateOrExpirationTimeOrInTheWrongFormatTheOrderIsInvalid() {
        for (Object[] c : new Object[][]{{"created_date", null}, {"expiration_time", null}, {"created_date", "ontem"},
                {"expiration_time", "trinta minutos"}}) {
            mockServer.reset();
            respondJson(created((String) c[0], c[1]));
            assertInvalidResponse();
        }
    }

    @Test
    void theValidityIsTheCreatedDatePlusTheExpirationTime() {
        respondJson(CheckoutProFixtures.created());

        PaymentGatewayResponse response = gateway.createPayment(new PaymentGatewayRequest(PAYMENT_ID, new BigDecimal("30.90")));

        assertThat(response.expiresAt()).isEqualTo(Instant.parse("2026-11-05T12:30:00Z"));
        mockServer.verify();
    }

    private void respondJson(Map<String, Object> order) {
        respondWith(withSuccess(CheckoutProFixtures.json(order), MediaType.APPLICATION_JSON));
    }

    private void respondWith(ResponseCreator creator) {
        mockServer.expect(requestTo(BASE_URL + "/v1/orders")).andRespond(creator);
    }

    private void assertInvalidResponse() {
        assertThatThrownBy(() -> gateway.createPayment(new PaymentGatewayRequest(PAYMENT_ID, new BigDecimal("30.90"))))
                .isInstanceOf(PaymentGatewayInvalidResponseException.class);
        mockServer.verify();
    }
}
