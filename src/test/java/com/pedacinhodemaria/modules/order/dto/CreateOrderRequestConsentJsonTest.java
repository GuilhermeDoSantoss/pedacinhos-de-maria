package com.pedacinhodemaria.modules.order.dto;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** O contrato JSON de criação de pedido com os campos opcionais de consentimento. */
class CreateOrderRequestConsentJsonTest {

    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    private CreateOrderRequest read(String consentFields) throws Exception {
        String json = "{\"customerName\":\"Maria Silva\",\"mealId\":\"meal-1\",\"pickupTime\":\"12:30\","
                + "\"orderType\":\"TAKEAWAY\",\"needsDisposableCutlery\":true,\"paymentMethod\":\"PIX\","
                + "\"phoneNumber\":\"(21) 99999-8888\"" + consentFields + "}";
        return mapper.readValue(json, CreateOrderRequest.class);
    }

    @Test
    void anExplicitTrueWithTheTextVersionIsRead() throws Exception {
        CreateOrderRequest request = read(",\"whatsappOptIn\":true,\"whatsappConsentTextVersion\":\"v1\"");

        assertThat(request.whatsappOptIn()).isTrue();
        assertThat(request.whatsappConsentTextVersion()).isEqualTo("v1");
    }

    @Test
    void clientsThatKnowNothingAboutConsentStillWork() throws Exception {
        CreateOrderRequest request = read("");

        assertThat(request.whatsappOptIn()).isNull();
        assertThat(request.whatsappConsentTextVersion()).isNull();
        assertThat(request.customerName()).isEqualTo("Maria Silva");
    }

    @Test
    void falseAndInvalidValuesAreNeverAConsentAndNeverRejectTheOrder() throws Exception {
        assertThat(read(",\"whatsappOptIn\":false").whatsappOptIn()).isFalse();
        for (String invalid : new String[]{"\"true\"", "\"sim\"", "1", "[true]", "{\"a\":true}"}) {
            CreateOrderRequest request = read(",\"whatsappOptIn\":" + invalid + ",\"whatsappConsentTextVersion\":\"v1\"");

            assertThat(request.whatsappOptIn()).as("valor: " + invalid).isNull();
            assertThat(request.whatsappConsentTextVersion()).as("o campo seguinte continua lido").isEqualTo("v1");
            assertThat(request.phoneNumber()).isEqualTo("(21) 99999-8888");
        }
    }

    @Test
    void anAbsurdlyLongTextVersionNeverRejectsTheOrderItJustMeansNoConsent() throws Exception {
        CreateOrderRequest request = read(",\"whatsappOptIn\":true,\"whatsappConsentTextVersion\":\"" + "x".repeat(5_000) + "\"");

        assertThat(request.whatsappConsentTextVersion()).as("o valor arbitrário não é guardado").isNull();
        assertThat(validator.validate(request)).as("campo opcional de consentimento nunca gera 400").isEmpty();
        assertThat(request.phoneNumber()).isEqualTo("(21) 99999-8888");
        assertThat(request.customerName()).isEqualTo("Maria Silva");
    }

    @Test
    void aTextVersionWithSymbolsOrTheWrongTypeIsDroppedWithoutBreakingTheNextFields() throws Exception {
        for (String invalid : new String[]{"\"v1; drop\"", "\"<b>v1</b>\"", "\"v 1\"", "\"\"", "1", "true", "[\"v1\"]", "{\"a\":1}"}) {
            CreateOrderRequest request = read(",\"whatsappConsentTextVersion\":" + invalid + ",\"whatsappOptIn\":true");

            assertThat(request.whatsappConsentTextVersion()).as("valor: " + invalid).isNull();
            assertThat(request.whatsappOptIn()).as("o campo seguinte continua lido").isTrue();
            assertThat(validator.validate(request)).as("valor: " + invalid).isEmpty();
        }
    }

    @Test
    void theConsentFieldsAreOptionalForValidation() throws Exception {
        assertThat(validator.validate(read(""))).isEmpty();
    }
}
