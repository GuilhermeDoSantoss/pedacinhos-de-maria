package com.pedacinhodemaria.modules.payment.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Smoke test REAL contra a API do Mercado Pago. Nunca roda na suíte normal:
 * o nome "*IT" não é coletado pelo Surefire e a classe exige DUAS variáveis
 * explícitas (abaixo).
 *
 * Sandbox e produção usam o MESMO host (api.mercadopago.com) e o token de
 * teste também começa com "APP_USR": não existe como o código distinguir os
 * dois. MERCADOPAGO_SANDBOX_TOKEN_IS_TEST=true é a declaração HUMANA de que o
 * token vem de "Credenciais de teste" de uma aplicação de TESTE. O token usado
 * aqui nunca é o da aplicação (MERCADOPAGO_ACCESS_TOKEN): se forem iguais, o
 * teste falha antes de qualquer chamada.
 *
 * Execução (nada disso é impresso nem versionado):
 *   MERCADOPAGO_SANDBOX_SMOKE=true \
 *   MERCADOPAGO_SANDBOX_TOKEN_IS_TEST=true \
 *   MERCADOPAGO_SANDBOX_ACCESS_TOKEN=<token de TESTE> \
 *   MERCADOPAGO_SANDBOX_PAYER_EMAIL=<e-mail do usuário comprador de TESTE> \
 *   [MERCADOPAGO_SANDBOX_PAYER_FIRST_NAME=<se a documentação de testes exigir>] \
 *   mvn -Dtest=MercadoPagoSandboxSmokeIT test
 *
 * Cria no máximo UMA order: a segunda chamada repete a mesma X-Idempotency-Key
 * e o mesmo corpo, e o teste FALHA se o provider não devolver a mesma order.
 * Imprime status e JSON reais SANITIZADOS (SandboxOutputSanitizer: sem QR code e sem
 * query string de URLs) para documentar o contrato.
 */
@EnabledIfEnvironmentVariable(named = "MERCADOPAGO_SANDBOX_SMOKE", matches = "true")
@EnabledIfEnvironmentVariable(named = "MERCADOPAGO_SANDBOX_TOKEN_IS_TEST", matches = "true")
class MercadoPagoSandboxSmokeIT {

    private static final String BASE_URL = "https://api.mercadopago.com";

    private final ObjectMapper mapper = new ObjectMapper();
    private final List<RawCall> rawCalls = new ArrayList<>();

    private record RawCall(int status, String body) {
    }

    @Test
    void criaOrderPixRealEExigeIdempotenciaQuandoARequisicaoEhRepetida() throws Exception {
        String token = System.getenv("MERCADOPAGO_SANDBOX_ACCESS_TOKEN");
        String payerEmail = System.getenv("MERCADOPAGO_SANDBOX_PAYER_EMAIL");
        String payerFirstName = System.getenv("MERCADOPAGO_SANDBOX_PAYER_FIRST_NAME");
        String applicationToken = System.getenv("MERCADOPAGO_ACCESS_TOKEN");

        // Pré-condições verificadas ANTES de qualquer chamada externa
        assertThat(token).as("MERCADOPAGO_SANDBOX_ACCESS_TOKEN deve estar definido").isNotBlank();
        assertThat(payerEmail).as("MERCADOPAGO_SANDBOX_PAYER_EMAIL deve estar definido").isNotBlank();
        if (applicationToken != null && !applicationToken.isBlank()) {
            // Booleano de propósito: isNotEqualTo(applicationToken) imprimiria os dois tokens na mensagem de falha.
            assertThat(token.equals(applicationToken)).as("o token do smoke não pode ser o token da aplicação").isFalse();
        }

        MercadoPagoPaymentGateway gateway = new MercadoPagoPaymentGateway(capturingBuilder(), BASE_URL, token);

        String paymentId = UUID.randomUUID().toString();
        PaymentGatewayRequest request = new PaymentGatewayRequest(paymentId, new BigDecimal("200.00"),
                new PaymentGatewayRequest.Payer(payerEmail, payerFirstName));

        PaymentGatewayResponse first = createOrDumpRaw(gateway, request);
        RawCall firstRaw = rawCalls.get(0);
        JsonNode firstJson = mapper.readTree(firstRaw.body());
        print("1ª chamada — HTTP " + firstRaw.status(), firstJson);

        JsonNode firstPayment = firstJson.path("transactions").path("payments").path(0);
        assertThat(first.providerTransactionId()).isNotBlank().isNotEqualTo(paymentId);
        assertThat(firstJson.path("id").asText()).isEqualTo(first.providerTransactionId());
        // Order ID e Payment ID do provider são identificadores distintos
        assertThat(firstPayment.path("id").asText()).isNotBlank().isNotEqualTo(first.providerTransactionId());
        assertThat(first.copyPaste()).isNotBlank();

        // QR: copyPaste é o texto (qr_code), qrCode é a imagem (qr_code_base64).
        // Booleano de propósito: isEqualTo imprimiria o QR completo na mensagem de falha.
        assertThat(Objects.equals(first.copyPaste(), firstPayment.path("payment_method").path("qr_code").asText()))
                .as("copyPaste deve ser o texto qr_code do provider").isTrue();
        assertThat(Objects.equals(first.qrCode(), firstPayment.path("payment_method").path("qr_code_base64").asText()))
                .as("qrCode deve ser a imagem qr_code_base64 do provider").isTrue();

        // Expiração: a do provider, não um relógio local
        String providerExpiration = firstPayment.path("date_of_expiration").asText();
        assertThat(providerExpiration).as("date_of_expiration em transactions.payments[0]").isNotBlank();
        assertThat(first.expiresAt()).isEqualTo(OffsetDateTime.parse(providerExpiration).toInstant());
        Instant now = Instant.now();
        assertThat(first.expiresAt())
                .as("expiração próxima das 24h solicitadas (PT24H)")
                .isBetween(now.plus(Duration.ofHours(23)), now.plus(Duration.ofHours(25)));

        // 2ª chamada: mesma chave e mesmo corpo. Qualquer exceção ou order diferente reprova o teste.
        PaymentGatewayResponse second = createOrDumpRaw(gateway, request);
        RawCall secondRaw = rawCalls.get(1);
        print("2ª chamada (repetida) — HTTP " + secondRaw.status(), mapper.readTree(secondRaw.body()));

        assertThat(rawCalls).hasSize(2);
        assertThat(second.providerTransactionId())
                .as("idempotência: a repetição deve devolver a MESMA order")
                .isEqualTo(first.providerTransactionId());
        assertThat(second.expiresAt())
                .as("a mesma order deve devolver a mesma expiração do provider")
                .isEqualTo(first.expiresAt());
    }

    /**
     * Se o provider rejeitar, o gateway lança uma exceção sem corpo (de
     * propósito). Neste teste explícito, e só nele, a resposta é impressa
     * (sanitizada) para diagnosticar o contrato — nunca a requisição (tem o token).
     */
    private PaymentGatewayResponse createOrDumpRaw(MercadoPagoPaymentGateway gateway, PaymentGatewayRequest request) {
        try {
            return gateway.createPayment(request);
        } catch (PaymentGatewayException ex) {
            rawCalls.forEach(call -> System.out.println("[MP-SANDBOX] resposta da falha: HTTP " + call.status() + " "
                    + SandboxOutputSanitizer.sanitizeBody(mapper, call.body())));
            throw ex;
        }
    }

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
        System.out.println("[MP-SANDBOX] " + title);
        System.out.println(mapper.writerWithDefaultPrettyPrinter().writeValueAsString(SandboxOutputSanitizer.sanitize(json)));
    }
}
