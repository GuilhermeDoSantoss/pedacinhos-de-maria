package com.pedacinhodemaria.modules.payment.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.http.client.BufferingClientHttpRequestFactory;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.util.StreamUtils;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Smoke test REAL contra a API do Mercado Pago. NUNCA roda na suíte normal:
 * o nome "*IT" não é coletado pelo Surefire e, mesmo se for, a classe só
 * habilita com MERCADOPAGO_SANDBOX_SMOKE=true.
 *
 * ATENÇÃO: sandbox e produção usam o MESMO host (api.mercadopago.com); o que
 * os separa é a credencial. Use SOMENTE o Access Token de um usuário/aplicação
 * de TESTE. Nenhum código aqui consegue detectar um token de produção.
 *
 * Execução (o token nunca é impresso; use variáveis de ambiente, nunca arquivo versionado):
 *   MERCADOPAGO_SANDBOX_SMOKE=true \
 *   MERCADOPAGO_SANDBOX_ACCESS_TOKEN=<token de TESTE> \
 *   MERCADOPAGO_SANDBOX_PAYER_EMAIL=<e-mail do usuário de teste, opcional> \
 *   mvn -Dtest=MercadoPagoSandboxSmokeIT test
 *
 * Cria no máximo UMA order: a segunda chamada reutiliza a mesma
 * X-Idempotency-Key. O teste imprime o status e o JSON reais (com
 * qr_code_base64 abreviado) para documentar o contrato observado.
 */
@EnabledIfEnvironmentVariable(named = "MERCADOPAGO_SANDBOX_SMOKE", matches = "true")
class MercadoPagoSandboxSmokeIT {

    private static final String BASE_URL = "https://api.mercadopago.com";
    private static final String DEFAULT_TEST_PAYER_EMAIL = "test_user_br@testuser.com";
    /** Valor documentado pelo Mercado Pago para provocar o cenário de sucesso no ambiente de teste. */
    private static final String SANDBOX_APPROVAL_SCENARIO = "APRO";

    private final ObjectMapper mapper = new ObjectMapper();
    private final List<RawCall> rawCalls = new ArrayList<>();

    private record RawCall(int status, String body) {
    }

    @Test
    void criaOrderPixRealEPreservaIdempotenciaQuandoARequisicaoEhRepetida() throws Exception {
        String token = System.getenv("MERCADOPAGO_SANDBOX_ACCESS_TOKEN");
        assertThat(token).as("MERCADOPAGO_SANDBOX_ACCESS_TOKEN deve estar definido").isNotBlank();
        String payerEmail = System.getenv().getOrDefault("MERCADOPAGO_SANDBOX_PAYER_EMAIL", DEFAULT_TEST_PAYER_EMAIL);

        MercadoPagoPaymentGateway gateway = new MercadoPagoPaymentGateway(
                capturingBuilder(), BASE_URL, token, payerEmail, SANDBOX_APPROVAL_SCENARIO);

        String paymentId = UUID.randomUUID().toString();
        PaymentGatewayRequest request = new PaymentGatewayRequest(paymentId, new BigDecimal("200.00"));

        // 1ª chamada: cria a order. Se o provider rejeitar, o gateway lança uma exceção
        // sem corpo (de propósito); aqui, e só neste teste explícito, imprimimos a
        // resposta bruta para diagnosticar o contrato.
        PaymentGatewayResponse first;
        try {
            first = gateway.createPayment(request);
        } catch (PaymentGatewayException ex) {
            rawCalls.forEach(call -> System.out.println(
                    "[MP-SANDBOX] resposta bruta da falha: HTTP " + call.status() + " " + call.body()));
            throw ex;
        }
        RawCall firstRaw = rawCalls.get(0);
        JsonNode firstJson = mapper.readTree(firstRaw.body());
        print("1ª chamada — HTTP " + firstRaw.status(), firstJson);

        assertThat(first.providerTransactionId()).isNotBlank().isNotEqualTo(paymentId);
        assertThat(first.qrCode()).isNotBlank();
        assertThat(first.copyPaste()).isNotBlank();
        assertThat(firstJson.path("id").asText()).isEqualTo(first.providerTransactionId());
        assertThat(firstJson.path("transactions").path("payments").path(0).path("payment_method")
                .path("qr_code").asText()).isEqualTo(first.qrCode());

        // 2ª chamada: mesma X-Idempotency-Key e mesmo corpo
        try {
            PaymentGatewayResponse second = gateway.createPayment(request);
            RawCall secondRaw = rawCalls.get(1);
            print("2ª chamada (repetida) — HTTP " + secondRaw.status(), mapper.readTree(secondRaw.body()));
            System.out.println("[MP-SANDBOX] IDEMPOTÊNCIA: a repetição devolveu id="
                    + second.providerTransactionId() + " (1ª: " + first.providerTransactionId() + ")");
            assertThat(second.providerTransactionId()).isEqualTo(first.providerTransactionId());
        } catch (PaymentGatewayException ex) {
            System.out.println("[MP-SANDBOX] IDEMPOTÊNCIA: a repetição lançou " + ex.getClass().getSimpleName());
            if (rawCalls.size() > 1) {
                System.out.println("[MP-SANDBOX] resposta bruta da repetição: HTTP " + rawCalls.get(1).status()
                        + " " + rawCalls.get(1).body());
            }
        }
    }

    /**
     * Builder com timeout, buffering e um interceptor que guarda status+corpo
     * da RESPOSTA (nunca a requisição, que carrega o Authorization).
     */
    private RestClient.Builder capturingBuilder() {
        JdkClientHttpRequestFactory jdk = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
        jdk.setReadTimeout(Duration.ofSeconds(20));

        ClientHttpRequestInterceptor capture = (request, body, execution) -> {
            ClientHttpResponse response = execution.execute(request, body);
            String raw = StreamUtils.copyToString(response.getBody(), StandardCharsets.UTF_8);
            rawCalls.add(new RawCall(response.getStatusCode().value(), raw));
            return response;
        };

        return RestClient.builder()
                .requestFactory(new BufferingClientHttpRequestFactory(jdk))
                .requestInterceptor(capture);
    }

    private void print(String title, JsonNode json) throws Exception {
        JsonNode copy = json.deepCopy();
        abbreviate(copy);
        System.out.println("[MP-SANDBOX] " + title);
        System.out.println(mapper.writerWithDefaultPrettyPrinter().writeValueAsString(copy));
    }

    private void abbreviate(JsonNode node) {
        if (node instanceof ObjectNode object) {
            JsonNode base64 = object.get("qr_code_base64");
            if (base64 != null && base64.isTextual()) {
                object.put("qr_code_base64", "<omitido, " + base64.asText().length() + " caracteres>");
            }
            Iterator<Map.Entry<String, JsonNode>> fields = object.fields();
            while (fields.hasNext()) {
                abbreviate(fields.next().getValue());
            }
        } else if (node.isArray()) {
            node.forEach(this::abbreviate);
        }
    }
}