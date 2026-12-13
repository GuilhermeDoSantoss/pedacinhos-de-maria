package com.pedacinhodemaria.modules.order.webhook;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pedacinhodemaria.modules.order.domain.WhatsAppDeliveryStatus;
import com.pedacinhodemaria.modules.order.webhook.ParsedWebhook.StatusEvent;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class WhatsAppWebhookParserTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static ParsedWebhook parse(String json) throws Exception {
        return WhatsAppWebhookParser.parse(MAPPER.readTree(json));
    }

    private static String envelope(String value) {
        return "{\"object\":\"whatsapp_business_account\",\"entry\":[{\"id\":\"WABA\",\"changes\":[{\"field\":\"messages\",\"value\":" + value + "}]}]}";
    }

    private static String status(String id, String status, String callback, String extra) {
        return "{\"id\":\"" + id + "\",\"status\":\"" + status + "\",\"timestamp\":\"1762690000\",\"recipient_id\":\"5521999998888\""
                + (callback == null ? "" : ",\"biz_opaque_callback_data\":\"" + callback + "\"") + extra + "}";
    }

    @Test
    void aSentStatusIsExtractedWithTheMessageIdTheOrderCodeAndTheProviderTimestamp() throws Exception {
        ParsedWebhook parsed = parse(envelope("{\"statuses\":[" + status("wamid.A", "sent", "PM-K7R2M9QX", "") + "]}"));

        assertThat(parsed.statuses()).hasSize(1);
        StatusEvent event = parsed.statuses().get(0);
        assertThat(event.messageId()).isEqualTo("wamid.A");
        assertThat(event.status()).isEqualTo(WhatsAppDeliveryStatus.SENT);
        assertThat(event.orderCode()).isEqualTo("PM-K7R2M9QX");
        assertThat(event.eventAt()).isEqualTo(Instant.ofEpochSecond(1762690000L));
        assertThat(event.errorCode()).isNull();
    }

    @Test
    void deliveredReadAndFailedAreRecognisedAndAFailureCarriesTheErrorCodeButNotItsText() throws Exception {
        ParsedWebhook parsed = parse(envelope("{\"statuses\":["
                + status("wamid.A", "delivered", "PM-AAAAAAAA", "") + ","
                + status("wamid.B", "read", "PM-BBBBBBBB", "") + ","
                + status("wamid.C", "failed", "PM-CCCCCCCC", ",\"errors\":[{\"code\":131026,\"title\":\"Message undeliverable\",\"message\":\"texto qualquer\"}]")
                + "]}"));

        assertThat(parsed.statuses()).extracting(StatusEvent::status)
                .containsExactly(WhatsAppDeliveryStatus.DELIVERED, WhatsAppDeliveryStatus.READ, WhatsAppDeliveryStatus.FAILED);
        assertThat(parsed.statuses().get(2).errorCode()).isEqualTo("131026");
        assertThat(parsed.statuses().toString()).doesNotContain("Message undeliverable").doesNotContain("texto qualquer");
    }

    @Test
    void aBatchWithSeveralEntriesAndChangesIsFullyRead() throws Exception {
        String json = "{\"object\":\"whatsapp_business_account\",\"entry\":["
                + "{\"changes\":[{\"field\":\"messages\",\"value\":{\"statuses\":[" + status("wamid.1", "sent", "PM-AAAAAAAA", "") + "]}}]},"
                + "{\"changes\":[{\"field\":\"messages\",\"value\":{\"statuses\":[" + status("wamid.2", "delivered", "PM-BBBBBBBB", "") + "," + status("wamid.3", "read", "PM-CCCCCCCC", "") + "]}}]}]}";

        assertThat(parse(json).statuses()).extracting(StatusEvent::messageId).containsExactly("wamid.1", "wamid.2", "wamid.3");
    }

    @Test
    void statusEventsThatCannotBeSafelyCorrelatedAreIgnored() throws Exception {
        String statuses = String.join(",",
                status("wamid.A", "deleted", "PM-AAAAAAAA", ""),
                status("wamid.B", "warning", "PM-AAAAAAAA", ""),
                status("", "sent", "PM-AAAAAAAA", ""),
                status("wamid.D", "sent", null, ""),
                status("wamid.E", "sent", "", ""),
                status("wamid.F", "sent", "../etc/passwd", ""),
                status("wamid.G", "sent", "x".repeat(40), ""),
                "{\"status\":\"sent\",\"biz_opaque_callback_data\":\"PM-AAAAAAAA\"}",
                "{\"id\":\"wamid.H\",\"biz_opaque_callback_data\":\"PM-AAAAAAAA\"}",
                "\"texto solto\"", "42", "null");

        ParsedWebhook parsed = parse(envelope("{\"statuses\":[" + statuses + "]}"));

        assertThat(parsed.statuses()).isEmpty();
        assertThat(parsed.ignored()).isEqualTo(12);
    }

    @Test
    void anInvalidTimestampDoesNotDiscardTheEvent() throws Exception {
        for (String ts : new String[]{"\"abc\"", "null", "{}", "\"99999999999999999999\"", "1e50"}) {
            String statusJson = "{\"id\":\"wamid.A\",\"status\":\"sent\",\"timestamp\":" + ts + ",\"biz_opaque_callback_data\":\"PM-AAAAAAAA\"}";

            ParsedWebhook parsed = parse(envelope("{\"statuses\":[" + statusJson + "]}"));

            assertThat(parsed.statuses()).as("timestamp: " + ts).hasSize(1);
            assertThat(parsed.statuses().get(0).eventAt()).isNull();
        }
        String numeric = "{\"id\":\"wamid.A\",\"status\":\"sent\",\"timestamp\":1762690000,\"biz_opaque_callback_data\":\"PM-AAAAAAAA\"}";
        assertThat(parse(envelope("{\"statuses\":[" + numeric + "]}")).statuses().get(0).eventAt()).isEqualTo(Instant.ofEpochSecond(1762690000L));
    }

    @Test
    void aCustomerWhoRepliesStopIsMappedToTheirPhoneKeyAndTheTextIsNeverKept() throws Exception {
        String message = "{\"from\":\"5521999998888\",\"id\":\"wamid.IN1\",\"timestamp\":\"1762690100\",\"type\":\"text\",\"text\":{\"body\":\"Parar!\"}}";

        ParsedWebhook parsed = parse(envelope("{\"contacts\":[{\"profile\":{\"name\":\"Maria Silva\"},\"wa_id\":\"5521999998888\"}],\"messages\":[" + message + "]}"));

        assertThat(parsed.optOutKeys()).containsExactly("2199998888");
        assertThat(parsed.toString()).doesNotContain("Parar").doesNotContain("Maria Silva").doesNotContain("5521999998888");
        assertThat(parsed.statuses()).isEmpty();
    }

    @Test
    void theSameNumberAsksTwiceAndIsRecordedOnce() throws Exception {
        String stop = "{\"from\":\"5521999998888\",\"type\":\"text\",\"text\":{\"body\":\"PARAR\"}}";
        String stopWithoutNinth = "{\"from\":\"552199998888\",\"type\":\"text\",\"text\":{\"body\":\"sair\"}}";

        assertThat(parse(envelope("{\"messages\":[" + stop + "," + stopWithoutNinth + "]}")).optOutKeys()).containsExactly("2199998888");
    }

    @Test
    void ordinaryRepliesAndOtherMessageTypesAreIgnored() throws Exception {
        String chat = "{\"from\":\"5521999998888\",\"type\":\"text\",\"text\":{\"body\":\"meu pedido está pronto?\"}}";
        String image = "{\"from\":\"5521999998888\",\"type\":\"image\",\"image\":{\"id\":\"1\"}}";
        String button = "{\"from\":\"5521999998888\",\"type\":\"button\",\"button\":{\"text\":\"PARAR\"}}";

        ParsedWebhook parsed = parse(envelope("{\"messages\":[" + chat + "," + image + "," + button + "]}"));

        assertThat(parsed.optOutKeys()).isEmpty();
        assertThat(parsed.ignored()).isEqualTo(3);
    }

    @Test
    void aStopRequestWithoutAUsablePhoneIsCountedNotGuessed() throws Exception {
        String noFrom = "{\"type\":\"text\",\"text\":{\"body\":\"PARAR\"}}";
        String foreign = "{\"from\":\"14155552671\",\"type\":\"text\",\"text\":{\"body\":\"STOP\"}}";

        ParsedWebhook parsed = parse(envelope("{\"messages\":[" + noFrom + "," + foreign + "]}"));

        assertThat(parsed.optOutKeys()).isEmpty();
        assertThat(parsed.unmappableOptOuts()).isEqualTo(2);
    }

    @Test
    void otherObjectsAndFieldsAreIgnoredWithoutErrors() throws Exception {
        assertThat(parse("{\"object\":\"page\",\"entry\":[]}").statuses()).isEmpty();
        assertThat(parse("{}").statuses()).isEmpty();
        assertThat(parse("{\"object\":\"whatsapp_business_account\"}").statuses()).isEmpty();
        ParsedWebhook templateUpdate = parse("{\"object\":\"whatsapp_business_account\",\"entry\":[{\"changes\":[{\"field\":\"message_template_status_update\",\"value\":{\"event\":\"APPROVED\"}}]}]}");
        assertThat(templateUpdate.statuses()).isEmpty();
        assertThat(templateUpdate.ignored()).isEqualTo(1);
    }

    @Test
    void structuresOfTheWrongTypeNeverThrow() throws Exception {
        for (String json : new String[]{
                "{\"object\":\"whatsapp_business_account\",\"entry\":\"x\"}",
                "{\"object\":\"whatsapp_business_account\",\"entry\":[1,\"a\",null,[]]}",
                "{\"object\":\"whatsapp_business_account\",\"entry\":[{\"changes\":{\"field\":\"messages\"}}]}",
                "{\"object\":\"whatsapp_business_account\",\"entry\":[{\"changes\":[{\"field\":\"messages\",\"value\":\"x\"}]}]}",
                "{\"object\":\"whatsapp_business_account\",\"entry\":[{\"changes\":[{\"field\":\"messages\",\"value\":{\"statuses\":{\"a\":1},\"messages\":\"x\"}}]}]}"}) {
            JsonNode node = MAPPER.readTree(json);

            ParsedWebhook parsed = WhatsAppWebhookParser.parse(node);

            assertThat(parsed.statuses()).as(json).isEmpty();
            assertThat(parsed.optOutKeys()).isEmpty();
        }
    }
}
