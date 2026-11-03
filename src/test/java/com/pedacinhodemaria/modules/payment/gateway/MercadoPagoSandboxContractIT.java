package com.pedacinhodemaria.modules.payment.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pedacinhodemaria.modules.payment.domain.PaymentEventType;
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
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Contrato REAL do backend com o Mercado Pago (somente credenciais e comprador de TESTE; nenhum pagamento real).
 * Nunca roda na suíte normal (*IT) e exige as mesmas variáveis do MercadoPagoSandboxSmokeIT, mais
 * MERCADOPAGO_SANDBOX_CONTRACT=true. Cria no máximo UMA order, a consulta, a cancela, cancela de novo e consulta de novo.
 *
 * Produz target/mp-contract-report.json (sem token, sem QR, sem e-mail) que separa FATO observado de hipótese:
 * currency presente?, BRL?, id da order, external_reference, valor, estado antes e depois do cancelamento, códigos HTTP
 * do cancelamento repetido e da repetição da criação após o cancelamento.
 *
 *   MERCADOPAGO_SANDBOX_SMOKE=true MERCADOPAGO_SANDBOX_TOKEN_IS_TEST=true MERCADOPAGO_SANDBOX_CONTRACT=true \
 *   MERCADOPAGO_SANDBOX_ACCESS_TOKEN=<token de TESTE> MERCADOPAGO_SANDBOX_PAYER_EMAIL=<comprador de TESTE> \
 *   mvn -Dtest=MercadoPagoSandboxContractIT test
 */
@EnabledIfEnvironmentVariable(named = "MERCADOPAGO_SANDBOX_SMOKE", matches = "true")
@EnabledIfEnvironmentVariable(named = "MERCADOPAGO_SANDBOX_TOKEN_IS_TEST", matches = "true")
@EnabledIfEnvironmentVariable(named = "MERCADOPAGO_SANDBOX_CONTRACT", matches = "true")
class MercadoPagoSandboxContractIT {

    private static final String BASE_URL = "https://api.mercadopago.com";

    private final ObjectMapper mapper = new ObjectMapper();
    private final List<RawCall> rawCalls = new ArrayList<>();

    private record RawCall(int status, String body) {
    }

    @Test
    void documentaOContratoRealDeCriacaoConsultaCancelamentoEReconciliacao() throws Exception {
        String token = System.getenv("MERCADOPAGO_SANDBOX_ACCESS_TOKEN");
        String payerEmail = System.getenv("MERCADOPAGO_SANDBOX_PAYER_EMAIL");
        String payerFirstName = System.getenv("MERCADOPAGO_SANDBOX_PAYER_FIRST_NAME");
        String applicationToken = System.getenv("MERCADOPAGO_ACCESS_TOKEN");
        assertThat(token).as("MERCADOPAGO_SANDBOX_ACCESS_TOKEN deve estar definido").isNotBlank();
        assertThat(payerEmail).as("MERCADOPAGO_SANDBOX_PAYER_EMAIL deve estar definido").isNotBlank();
        if (applicationToken != null && !applicationToken.isBlank()) {
            assertThat(token.equals(applicationToken)).as("o token do teste não pode ser o token da aplicação").isFalse();
        }

        MercadoPagoPaymentGateway gateway = new MercadoPagoPaymentGateway(capturingBuilder(), BASE_URL, token);
        String paymentId = UUID.randomUUID().toString();
        BigDecimal amount = new BigDecimal("200.00");
        PaymentGatewayRequest request = new PaymentGatewayRequest(paymentId, amount,
                new PaymentGatewayRequest.Payer(payerEmail, payerFirstName));
        ObjectNode report = mapper.createObjectNode();

        // 1. criação
        PaymentGatewayResponse created = gateway.createPayment(request);
        String orderId = created.providerTransactionId();
        report.put("create.httpStatus", rawCalls.get(0).status());
        report.put("create.orderIdPresent", !orderId.isBlank());
        report.put("create.orderIdDiffersFromPaymentId", !orderId.equals(paymentId));

        // 2. consulta (o que reconciliação e adoção usam)
        int before = rawCalls.size();
        PaymentGatewayStatus fetched = gateway.fetchPayment(orderId);
        JsonNode fetchedJson = mapper.readTree(rawCalls.get(before).body());
        report.put("fetch.httpStatus", rawCalls.get(before).status());
        report.put("fetch.currencyPresent", fetchedJson.hasNonNull("currency"));
        report.put("fetch.currencyValue", fetchedJson.path("currency").asText(""));
        report.put("fetch.idMatches", orderId.equals(fetched.providerTransactionId()));
        report.put("fetch.externalReferenceMatchesPaymentId", paymentId.equals(fetched.externalReference()));
        report.put("fetch.amountMatches", fetched.amount() != null && amount.compareTo(fetched.amount()) == 0);
        report.put("fetch.rawStatus", fetchedJson.path("status").asText(""));
        report.put("fetch.rawStatusDetail", fetchedJson.path("status_detail").asText(""));
        report.put("fetch.mappedState", String.valueOf(fetched.state()));

        // 3. cancelamento e estado final
        int beforeCancel = rawCalls.size();
        PaymentGatewayStatus cancelled = gateway.cancelPayment(orderId);
        report.put("cancel.httpStatusOfPost", rawCalls.get(beforeCancel).status());
        report.put("cancel.mappedState", String.valueOf(cancelled.state()));
        report.put("cancel.currencyPresentAfter", cancelled.currency() != null);

        // 4. cancelamento repetido (idempotência do cancelamento no provedor)
        int beforeAgain = rawCalls.size();
        PaymentGatewayStatus again = gateway.cancelPayment(orderId);
        report.put("cancelAgain.httpStatusOfPost", rawCalls.get(beforeAgain).status());
        report.put("cancelAgain.mappedState", String.valueOf(again.state()));

        // 5. repetição da MESMA criação (mesma chave e corpo) depois do cancelamento: fato observado, sem juízo
        int beforeReplay = rawCalls.size();
        String replayOutcome;
        try {
            PaymentGatewayResponse replay = gateway.createPayment(request);
            replayOutcome = orderId.equals(replay.providerTransactionId()) ? "MESMA_ORDER" : "OUTRA_ORDER";
        } catch (PaymentGatewayException ex) {
            replayOutcome = "EXCECAO_" + ex.getClass().getSimpleName();
        }
        report.put("replayAfterCancel.outcome", replayOutcome);
        report.put("replayAfterCancel.httpStatus", rawCalls.size() > beforeReplay ? rawCalls.get(beforeReplay).status() : -1);

        Path out = Path.of("target", "mp-contract-report.json");
        Files.createDirectories(out.getParent());
        Files.writeString(out, mapper.writerWithDefaultPrettyPrinter().writeValueAsString(report));
        System.out.println("[MP-SANDBOX] relatório do contrato (sem segredos):\n" + mapper.writerWithDefaultPrettyPrinter().writeValueAsString(report));

        // Asserções = o que o backend PRECISA do provedor; a presença de currency é registrada, não imposta.
        assertThat(fetched.providerTransactionId()).isEqualTo(orderId);
        assertThat(fetched.externalReference()).isEqualTo(paymentId);
        assertThat(fetched.amount()).isEqualByComparingTo(amount);
        assertThat(fetched.state()).as("order recém-criada deve estar pendente").isEqualTo(PaymentEventType.PROVIDER_ACCEPTED);
        if (fetched.currency() != null) {
            assertThat(fetched.currency()).isEqualTo("BRL");
        }
        assertThat(cancelled.state()).as("depois do cancelamento a order deve estar encerrada, nunca pendente")
                .isIn(PaymentEventType.PAYMENT_CANCELLED, PaymentEventType.PAYMENT_EXPIRED, PaymentEventType.PAYMENT_FAILED);
        assertThat(again.state()).isEqualTo(cancelled.state());
    }

    private RestClient.Builder capturingBuilder() {
        JdkClientHttpRequestFactory jdk = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
        jdk.setReadTimeout(Duration.ofSeconds(20));
        ClientHttpRequestInterceptor capture = (req, body, execution) -> {
            ClientHttpResponse response = execution.execute(req, body);
            String raw = StreamUtils.copyToString(response.getBody(), StandardCharsets.UTF_8);
            rawCalls.add(new RawCall(response.getStatusCode().value(), raw));
            return response;
        };
        return RestClient.builder().requestFactory(new BufferingClientHttpRequestFactory(jdk)).requestInterceptor(capture);
    }
}
