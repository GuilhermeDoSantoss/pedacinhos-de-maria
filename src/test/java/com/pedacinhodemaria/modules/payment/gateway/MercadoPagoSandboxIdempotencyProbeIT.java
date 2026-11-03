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
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Sonda de RETENÇÃO da chave de idempotência (X-Idempotency-Key) do PIX online, em DUAS FASES com intervalo à sua escolha.
 * Só credenciais e comprador de TESTE. Cada fase é uma execução separada; as duas gravam em target/mp-idempotency-probe.json.
 *
 *   Fase 1 (cria UMA order e grava a chave, o corpo e a hora):
 *     MERCADOPAGO_SANDBOX_SMOKE=true MERCADOPAGO_SANDBOX_TOKEN_IS_TEST=true MERCADOPAGO_SANDBOX_PROBE_PHASE=create \
 *     MERCADOPAGO_SANDBOX_ACCESS_TOKEN=... MERCADOPAGO_SANDBOX_PAYER_EMAIL=... mvn -Dtest=MercadoPagoSandboxIdempotencyProbeIT test
 *   Fase 2 (após 5 min, 30 min, 1 h, 6 h, 24 h, 25 h...; repete a MESMA chave e o MESMO corpo e REGISTRA o que o provedor fez):
 *     ... MERCADOPAGO_SANDBOX_PROBE_PHASE=replay ... mvn -Dtest=MercadoPagoSandboxIdempotencyProbeIT test
 *
 * Cada repetição vira uma linha em "replays" (minutos decorridos, mesma order ou outra, HTTP). Uma "OUTRA_ORDER" é a prova de que a
 * chave NÃO era mais retida naquele intervalo (e cria outra order de TESTE). "MESMA_ORDER" prova retenção SÓ até aquele intervalo
 * no sandbox; não prova produção. O backend não repete criação por padrão e este teste não muda isso.
 */
@EnabledIfEnvironmentVariable(named = "MERCADOPAGO_SANDBOX_SMOKE", matches = "true")
@EnabledIfEnvironmentVariable(named = "MERCADOPAGO_SANDBOX_TOKEN_IS_TEST", matches = "true")
class MercadoPagoSandboxIdempotencyProbeIT {

    private static final String BASE_URL = "https://api.mercadopago.com";
    private static final Path PROBE = Path.of("target", "mp-idempotency-probe.json");

    private final ObjectMapper mapper = new ObjectMapper();
    private final List<Integer> httpStatuses = new ArrayList<>();

    private MercadoPagoPaymentGateway gateway() {
        String token = System.getenv("MERCADOPAGO_SANDBOX_ACCESS_TOKEN");
        String applicationToken = System.getenv("MERCADOPAGO_ACCESS_TOKEN");
        assertThat(token).as("MERCADOPAGO_SANDBOX_ACCESS_TOKEN deve estar definido").isNotBlank();
        if (applicationToken != null && !applicationToken.isBlank()) {
            assertThat(token.equals(applicationToken)).as("o token da sonda não pode ser o da aplicação").isFalse();
        }
        JdkClientHttpRequestFactory jdk = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
        jdk.setReadTimeout(Duration.ofSeconds(20));
        ClientHttpRequestInterceptor capture = (req, body, execution) -> {
            ClientHttpResponse response = execution.execute(req, body);
            StreamUtils.copyToString(response.getBody(), StandardCharsets.UTF_8);
            httpStatuses.add(response.getStatusCode().value());
            return response;
        };
        RestClient.Builder builder = RestClient.builder()
                .requestFactory(new BufferingClientHttpRequestFactory(jdk)).requestInterceptor(capture);
        return new MercadoPagoPaymentGateway(builder, BASE_URL, token);
    }

    private PaymentGatewayRequest request(String paymentId) {
        String email = System.getenv("MERCADOPAGO_SANDBOX_PAYER_EMAIL");
        assertThat(email).as("MERCADOPAGO_SANDBOX_PAYER_EMAIL deve estar definido").isNotBlank();
        return new PaymentGatewayRequest(paymentId, new BigDecimal("200.00"),
                new PaymentGatewayRequest.Payer(email, System.getenv("MERCADOPAGO_SANDBOX_PAYER_FIRST_NAME")));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "MERCADOPAGO_SANDBOX_PROBE_PHASE", matches = "create")
    void fase1CriaUmaOrderEGravaAChave() throws Exception {
        String paymentId = UUID.randomUUID().toString();
        PaymentGatewayResponse created = gateway().createPayment(request(paymentId));
        ObjectNode state = mapper.createObjectNode();
        state.put("paymentId", paymentId);
        state.put("orderId", created.providerTransactionId());
        state.put("createdAt", Instant.now().toString());
        state.putArray("replays");
        Files.createDirectories(PROBE.getParent());
        Files.writeString(PROBE, mapper.writerWithDefaultPrettyPrinter().writeValueAsString(state));
        System.out.println("[MP-SANDBOX] fase 1 gravada em " + PROBE + " (sem segredos). Execute a fase 2 depois do intervalo desejado.");
        assertThat(created.providerTransactionId()).isNotBlank();
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "MERCADOPAGO_SANDBOX_PROBE_PHASE", matches = "replay")
    void fase2RepeteAMesmaChaveERegistraOQueOProvedorFez() throws Exception {
        assertThat(Files.exists(PROBE)).as("execute a fase 1 antes (target/ não pode ter sido limpo)").isTrue();
        JsonNode state = mapper.readTree(Files.readString(PROBE));
        String paymentId = state.path("paymentId").asText();
        String orderId = state.path("orderId").asText();
        long minutes = Duration.between(Instant.parse(state.path("createdAt").asText()), Instant.now()).toMinutes();

        String outcome;
        try {
            PaymentGatewayResponse replay = gateway().createPayment(request(paymentId));
            outcome = orderId.equals(replay.providerTransactionId()) ? "MESMA_ORDER" : "OUTRA_ORDER";
        } catch (PaymentGatewayException ex) {
            outcome = "EXCECAO_" + ex.getClass().getSimpleName();
        }
        ObjectNode row = mapper.createObjectNode();
        row.put("minutesSinceCreate", minutes);
        row.put("outcome", outcome);
        row.put("httpStatus", httpStatuses.isEmpty() ? -1 : httpStatuses.get(0));
        ((ObjectNode) state).withArray("replays").add(row);
        Files.writeString(PROBE, mapper.writerWithDefaultPrettyPrinter().writeValueAsString(state));
        System.out.println("[MP-SANDBOX] repetição após " + minutes + " min: " + outcome + " (HTTP " + row.get("httpStatus").asInt() + ")");
        // Sem asserção sobre o resultado: a sonda REGISTRA o fato; quem decide é a política documentada.
    }
}
