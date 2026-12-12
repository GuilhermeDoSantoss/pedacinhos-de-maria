package com.pedacinhodemaria.modules.payment.gateway;

import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import static com.pedacinhodemaria.modules.payment.gateway.CheckoutProFixtures.NOT_ALLOWED_TYPES;
import static com.pedacinhodemaria.modules.payment.gateway.CheckoutProFixtures.RETURN_URL;
import static org.assertj.core.api.Assertions.assertThat;

class ChargeCreationReadinessTest {

    private static final String BASE_URL = "https://api.mercadopago.com";

    private static MercadoPagoPaymentGateway gateway(String token, String returnUrl, String notAllowedTypes) {
        return new MercadoPagoPaymentGateway(RestClient.builder(), BASE_URL, token, returnUrl, notAllowedTypes);
    }

    @Test
    void theSimulatedGatewayIsReady() {
        FakePaymentGateway gateway = new FakePaymentGateway();
        assertThat(gateway.canCreateCharges()).isTrue();
        assertThat(gateway.unavailableReason()).isNull();
    }

    @Test
    void theCheckoutGatewayIsReadyWithTokenHttpsReturnUrlAndRestrictions() {
        MercadoPagoPaymentGateway gateway = gateway("token", RETURN_URL, NOT_ALLOWED_TYPES);
        assertThat(gateway.canCreateCharges()).isTrue();
        assertThat(gateway.unavailableReason()).isNull();
    }

    @Test
    void theCheckoutGatewayIsNotReadyWithoutTheReturnUrl() {
        for (String url : new String[]{"", "  ", "http://pedacinho.example.com/", "pedacinho.example.com", "https://x.example.com/#a"}) {
            MercadoPagoPaymentGateway gateway = gateway("token", url, NOT_ALLOWED_TYPES);
            assertThat(gateway.canCreateCharges()).as(url).isFalse();
            assertThat(gateway.unavailableReason()).contains("return-url");
        }
    }

    @Test
    void theCheckoutGatewayIsNotReadyWithoutTheTokenOrWithoutRestrictions() {
        assertThat(gateway(" ", RETURN_URL, NOT_ALLOWED_TYPES).canCreateCharges()).isFalse();
        assertThat(gateway(" ", RETURN_URL, NOT_ALLOWED_TYPES).unavailableReason()).contains("Token");
        assertThat(gateway("token", RETURN_URL, "").canCreateCharges()).isFalse();
        assertThat(gateway("token", RETURN_URL, " , ").unavailableReason()).contains("PIX");
    }

    @Test
    void thePixTypeCanNeverBeExcluded() {
        MercadoPagoPaymentGateway gateway = gateway("token", RETURN_URL, NOT_ALLOWED_TYPES + ",bank_transfer");
        assertThat(gateway.canCreateCharges()).isFalse();
        assertThat(gateway.unavailableReason()).contains("bank_transfer");
        assertThat(gateway("token", RETURN_URL, NOT_ALLOWED_TYPES + ",pix").canCreateCharges()).isFalse();
    }

    @Test
    void everyRequiredTypeMustBeExcludedAndTheMissingOnesAreNamed() {
        MercadoPagoPaymentGateway withoutWallet = gateway("token", RETURN_URL, "credit_card,debit_card,ticket,account_money");
        assertThat(withoutWallet.canCreateCharges()).isFalse();
        assertThat(withoutWallet.unavailableReason()).contains("wallet");

        MercadoPagoPaymentGateway onlyCards = gateway("token", RETURN_URL, "credit_card,debit_card");
        assertThat(onlyCards.unavailableReason()).contains("ticket", "account_money", "wallet");
    }

    @Test
    void digitalWalletIsNotAValidTypeAndWalletIsTheDocumentedOne() {
        MercadoPagoPaymentGateway gateway = gateway("token", RETURN_URL, "digital_wallet," + NOT_ALLOWED_TYPES);
        assertThat(gateway.canCreateCharges()).isFalse();
        assertThat(gateway.unavailableReason()).contains("wallet");
        assertThat(gateway("token", RETURN_URL, NOT_ALLOWED_TYPES).canCreateCharges()).isTrue();
    }

    @Test
    void malformedTypesOrIdsMakeTheGatewayNotReady() {
        for (String types : new String[]{NOT_ALLOWED_TYPES + ",Credit Card", NOT_ALLOWED_TYPES + ",x;y", NOT_ALLOWED_TYPES + ",1abc"}) {
            assertThat(gateway("token", RETURN_URL, types).canCreateCharges()).as(types).isFalse();
        }
        MercadoPagoPaymentGateway badId = new MercadoPagoPaymentGateway(RestClient.builder(), BASE_URL, "token",
                RETURN_URL, NOT_ALLOWED_TYPES, "Pec!", null);
        assertThat(badId.canCreateCharges()).isFalse();
        MercadoPagoPaymentGateway pixId = new MercadoPagoPaymentGateway(RestClient.builder(), BASE_URL, "token",
                RETURN_URL, NOT_ALLOWED_TYPES, "pix", null);
        assertThat(pixId.canCreateCharges()).isFalse();
        assertThat(pixId.unavailableReason()).contains("PIX");
    }

    @Test
    void extraTypesAndNonPixBankTransferIdsAreAcceptedWhenWellFormed() {
        MercadoPagoPaymentGateway gateway = new MercadoPagoPaymentGateway(RestClient.builder(), BASE_URL, "token",
                RETURN_URL, NOT_ALLOWED_TYPES + ",atm,digital_currency", "pec", null);
        assertThat(gateway.canCreateCharges()).isTrue();
    }

    @Test
    void theConvenienceConstructorLeavesTheGatewayNotReady() {
        assertThat(new MercadoPagoPaymentGateway(RestClient.builder(), BASE_URL, "token").canCreateCharges()).isFalse();
    }
}
