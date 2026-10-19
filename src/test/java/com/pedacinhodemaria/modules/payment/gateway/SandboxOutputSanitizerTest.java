package com.pedacinhodemaria.modules.payment.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SandboxOutputSanitizerTest {

    private static final String QR_TEXT = "00020126580014br.gov.bcb.pix0136chave-secreta-do-qr";
    private static final String QR_IMAGE = "iVBORw0KGgoAAAANSUhEUgAAAfake";
    private static final String TICKET = "https://www.mercadopago.com.br/sandbox/payments/123/ticket?caller_id=999&hash=abc-segredo";

    private final ObjectMapper mapper = new ObjectMapper();

    private static final String BODY = """
            {"id":"ORD1","status":"action_required","status_detail":"waiting_transfer",
             "transactions":{"payments":[{"id":"PAY1","date_of_expiration":"2026-10-08T14:32:10.000-03:00",
             "payment_method":{"qr_code":"%s","qr_code_base64":"%s","ticket_url":"%s"}}]}}
            """.formatted(QR_TEXT, QR_IMAGE, TICKET);

    @Test
    void omiteQrCodeTextoEImagemMantendoSoOTamanho() {
        String out = SandboxOutputSanitizer.sanitizeBody(mapper, BODY);

        assertThat(out).doesNotContain(QR_TEXT).doesNotContain(QR_IMAGE);
        assertThat(out).contains("<omitido, " + QR_TEXT.length() + " caracteres>");
        assertThat(out).contains("<omitido, " + QR_IMAGE.length() + " caracteres>");
    }

    @Test
    void removeQueryStringDeUrlsMantendoHostECaminho() {
        String out = SandboxOutputSanitizer.sanitizeBody(mapper, BODY);

        assertThat(out).doesNotContain("caller_id").doesNotContain("hash=").doesNotContain("abc-segredo");
        assertThat(out).contains("https://www.mercadopago.com.br/sandbox/payments/123/ticket?<parâmetros omitidos>");
    }

    @Test
    void mantemIdsStatusEDataDeExpiracao() {
        String out = SandboxOutputSanitizer.sanitizeBody(mapper, BODY);

        assertThat(out).contains("ORD1", "PAY1", "action_required", "waiting_transfer",
                "2026-10-08T14:32:10.000-03:00");
    }

    @Test
    void corpoNaoJsonNuncaEhRepetidoNaSaida() {
        String out = SandboxOutputSanitizer.sanitizeBody(mapper, "token=segredo isto nao e json");

        assertThat(out).doesNotContain("segredo").contains("não-JSON");
    }

    @Test
    void naoAlteraOJsonOriginal() throws Exception {
        JsonNode original = mapper.readTree(BODY);

        SandboxOutputSanitizer.sanitize(original);

        assertThat(original.toString()).contains(QR_TEXT).contains(QR_IMAGE).contains("hash=abc-segredo");
    }
}