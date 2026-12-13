package com.pedacinhodemaria.modules.order.service;

import com.pedacinhodemaria.shared.exception.WhatsAppMessageRejectedException;
import com.pedacinhodemaria.shared.exception.WhatsAppMessageRejectedException.Category;
import com.pedacinhodemaria.shared.exception.WhatsAppResultUnknownException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WhatsAppCloudApiResponseInterpreterTest {

    private static final String ACCEPTED_BODY = """
            {"messaging_product":"whatsapp","contacts":[{"input":"5521999998888","wa_id":"5521999998888"}],
             "messages":[{"id":"wamid.HBgLabc123"}]}""";

    private static final String ERROR_BODY = """
            {"error":{"message":"(#131047) Re-engagement message","type":"OAuthException","code":131047,
             "fbtrace_id":"AbCdEf123"}}""";

    @Test
    void acceptedResponseReturnsTheProviderMessageId() {
        assertThat(WhatsAppCloudApiResponseInterpreter.interpret(200, ACCEPTED_BODY)).isEqualTo("wamid.HBgLabc123");
    }

    @Test
    void successWithoutMessageIdIsNotConfirmed() {
        for (String body : new String[]{null, "", "   ", "not json", "{}", "{\"messages\":[]}", "{\"messages\":[{\"id\":\"\"}]}",
                "{\"messages\":[{\"id\":42}]}"}) {
            assertThatThrownBy(() -> WhatsAppCloudApiResponseInterpreter.interpret(200, body))
                    .as("corpo: " + body)
                    .isInstanceOfSatisfying(WhatsAppResultUnknownException.class, ex -> {
                        assertThat(ex.getReason()).isEqualTo("HTTP_200_WITHOUT_MESSAGE_ID");
                        assertThat(ex.getHttpStatus().value()).isEqualTo(502);
                    });
        }
    }

    @Test
    void clientErrorIsARejectionCarryingTheProviderErrorCode() {
        assertThatThrownBy(() -> WhatsAppCloudApiResponseInterpreter.interpret(400, ERROR_BODY))
                .isInstanceOfSatisfying(WhatsAppMessageRejectedException.class, ex -> {
                    assertThat(ex.getProviderCode()).isEqualTo("131047");
                    assertThat(ex.getHttpStatus().value()).isEqualTo(502);
                    assertThat(ex.getMessage()).doesNotContain("Re-engagement").doesNotContain("131047");
                });
    }

    @Test
    void clientErrorWithoutReadableBodyFallsBackToTheHttpStatus() {
        for (int status : new int[]{400, 401, 403, 404, 429}) {
            assertThatThrownBy(() -> WhatsAppCloudApiResponseInterpreter.interpret(status, "<html>oops</html>"))
                    .isInstanceOfSatisfying(WhatsAppMessageRejectedException.class,
                            ex -> assertThat(ex.getProviderCode()).isEqualTo("HTTP_" + status));
        }
    }

    @Test
    void serverErrorsAndOtherStatusesWithoutAKnownCodeAreIndeterminateNotRejected() {
        // Sem código de erro reconhecível (ex.: página de um proxy), o status HTTP decide; um 5xx nunca é "recusada".
        for (String body : new String[]{"{}", "<html>bad gateway</html>", "", null}) {
            for (int status : new int[]{500, 502, 503, 504, 302, 100}) {
                assertThatThrownBy(() -> WhatsAppCloudApiResponseInterpreter.interpret(status, body))
                        .isInstanceOfSatisfying(WhatsAppResultUnknownException.class, ex -> {
                            assertThat(ex.getReason()).isEqualTo("HTTP_" + status);
                            assertThat(ex.getHttpStatus().value()).isEqualTo(502);
                        });
            }
        }
    }

    @Test
    void aKnownDefinitiveCodeDecidesEvenWhenTheHttpStatusIsAServerError() {
        // A Meta pede para basear o tratamento no código; alguns erros definitivos voltam como 500.
        for (int status : new int[]{400, 403, 404, 500}) {
            assertThatThrownBy(() -> WhatsAppCloudApiResponseInterpreter.interpret(status, errorBody(131045)))
                    .isInstanceOfSatisfying(WhatsAppMessageRejectedException.class, ex -> {
                        assertThat(ex.getProviderCode()).isEqualTo("131045");
                        assertThat(ex.getCategory()).isEqualTo(Category.CONFIGURATION);
                    });
        }
        assertThatThrownBy(() -> WhatsAppCloudApiResponseInterpreter.interpret(500, errorBody(3)))
                .isInstanceOfSatisfying(WhatsAppMessageRejectedException.class,
                        ex -> assertThat(ex.getCategory()).isEqualTo(Category.CONFIGURATION));
    }

    @Test
    void definitiveCodesAreGroupedByWhatToDoAboutThem() {
        assertCategory(Category.CONFIGURATION, 0, 3, 10, 190, 200, 250, 299, 131005, 368, 130497, 131031, 131037, 131042, 131045);
        assertCategory(Category.THROTTLED, 4, 80007, 130429, 131048, 131056);
        assertCategory(Category.TEMPLATE, 131047, 132000, 132001, 132005, 132007, 132012, 132015, 132016);
        assertCategory(Category.RECIPIENT, 131021, 131026);
        assertCategory(Category.OTHER, 33, 100, 131008, 131009, 131049, 131051, 131053, 131063, 135000);
    }

    @Test
    void genericOrServiceErrorsMayHaveBeenProcessedSoTheyAreIndeterminateAtAnyStatus() {
        for (int code : new int[]{1, 2, 131000, 131016, 131057, 133004}) {
            for (int status : new int[]{400, 500, 503}) {
                assertThatThrownBy(() -> WhatsAppCloudApiResponseInterpreter.interpret(status, errorBody(code)))
                        .as("código " + code + " status " + status)
                        .isInstanceOfSatisfying(WhatsAppResultUnknownException.class, ex -> {
                            assertThat(ex.getReason()).isEqualTo("PROVIDER_" + code);
                            assertThat(ex.getHttpStatus().value()).isEqualTo(502);
                        });
            }
        }
    }

    @Test
    void anUnlistedCodeFallsBackToTheHttpStatusRule() {
        assertThatThrownBy(() -> WhatsAppCloudApiResponseInterpreter.interpret(400, errorBody(999999)))
                .isInstanceOfSatisfying(WhatsAppMessageRejectedException.class, ex -> {
                    assertThat(ex.getProviderCode()).isEqualTo("999999");
                    assertThat(ex.getCategory()).isEqualTo(Category.OTHER);
                });
        assertThatThrownBy(() -> WhatsAppCloudApiResponseInterpreter.interpret(500, errorBody(999999)))
                .isInstanceOfSatisfying(WhatsAppResultUnknownException.class,
                        ex -> assertThat(ex.getReason()).isEqualTo("HTTP_500"));
    }

    @Test
    void userFacingMessagesDependOnlyOnTheCategoryAndNeverExposeProviderDetails() {
        java.util.Set<String> messages = new java.util.HashSet<>();
        for (Category category : Category.values()) {
            String message = new WhatsAppMessageRejectedException("131047", category).getMessage();
            assertThat(message).as(category.name()).doesNotContainPattern("\\d{3}").doesNotContain("Meta").contains("não foi enviado");
            messages.add(message);
        }
        assertThat(messages).as("cada categoria orienta de um jeito").hasSize(Category.values().length);
    }

    private static String errorBody(int code) {
        return "{\"error\":{\"message\":\"(#" + code + ") qualquer texto\",\"type\":\"OAuthException\",\"code\":" + code
                + ",\"fbtrace_id\":\"Trace123\"}}";
    }

    private static void assertCategory(Category expected, int... codes) {
        for (int code : codes) {
            assertThatThrownBy(() -> WhatsAppCloudApiResponseInterpreter.interpret(400, errorBody(code)))
                    .as("código " + code)
                    .isInstanceOfSatisfying(WhatsAppMessageRejectedException.class, ex -> {
                        assertThat(ex.getCategory()).isEqualTo(expected);
                        assertThat(ex.getProviderCode()).isEqualTo(String.valueOf(code));
                    });
        }
    }

    @Test
    void oversizedBodyIsTreatedAsUnreadable() {
        String huge = "{\"messages\":[{\"id\":\"" + "x".repeat(70_000) + "\"}]}";
        assertThatThrownBy(() -> WhatsAppCloudApiResponseInterpreter.interpret(200, huge))
                .isInstanceOf(WhatsAppResultUnknownException.class);
    }

    @Test
    void traceIdIsReadWhenPresent() {
        assertThat(WhatsAppCloudApiResponseInterpreter.traceId(ERROR_BODY)).isEqualTo("AbCdEf123");
        assertThat(WhatsAppCloudApiResponseInterpreter.traceId("garbage")).isNull();
        assertThat(WhatsAppCloudApiResponseInterpreter.traceId(null)).isNull();
    }
}
