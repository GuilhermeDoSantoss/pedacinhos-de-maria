package com.pedacinhodemaria.modules.payment.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Contrato REAL do Checkout Pro via Orders API, somente com credenciais de TESTE; nenhum pagamento é feito.
 * Nunca roda na suíte normal e exige variáveis explícitas:
 *
 *   MERCADOPAGO_SANDBOX_SMOKE=true MERCADOPAGO_SANDBOX_TOKEN_IS_TEST=true MERCADOPAGO_SANDBOX_CHECKOUT_PRO=true
 *   MERCADOPAGO_SANDBOX_ACCESS_TOKEN=<token de TESTE> MERCADOPAGO_SANDBOX_RETURN_URL=<https://...>
 *   mvn -Dtest=MercadoPagoCheckoutProSandboxIT test
 *
 * Cria orders de teste sem payer, consulta, repete a criação com a mesma chave, tenta a mesma chave com outro
 * valor, cancela e lista os meios de pagamento da conta para conferir se a lista de tipos excluídos deixa só o
 * PIX. Grava target/mp-checkout-pro-contract-report.json (sem token, sem ids e sem a URL completa) separando
 * fato observado do que só um comprador de teste, no navegador, consegue confirmar (campo manualChecklist).
 */
@EnabledIfEnvironmentVariable(named = "MERCADOPAGO_SANDBOX_SMOKE", matches = "true")
@EnabledIfEnvironmentVariable(named = "MERCADOPAGO_SANDBOX_TOKEN_IS_TEST", matches = "true")
@EnabledIfEnvironmentVariable(named = "MERCADOPAGO_SANDBOX_CHECKOUT_PRO", matches = "true")
class MercadoPagoCheckoutProSandboxIT {

    private static final String BASE_URL = "https://api.mercadopago.com";

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void documentaOContratoRealDoCheckoutPro() throws Exception {
        String token = System.getenv("MERCADOPAGO_SANDBOX_ACCESS_TOKEN");
        String returnUrl = System.getenv("MERCADOPAGO_SANDBOX_RETURN_URL");
        assertThat(token).as("MERCADOPAGO_SANDBOX_ACCESS_TOKEN deve estar definido").isNotBlank();
        assertThat(returnUrl).as("MERCADOPAGO_SANDBOX_RETURN_URL deve estar definido (https)").startsWith("https://");

        MercadoPagoPaymentGateway gateway = new MercadoPagoPaymentGateway(
                RestClient.builder(), BASE_URL, token, returnUrl, CheckoutProFixtures.NOT_ALLOWED_TYPES);
        RestClient raw = RestClient.builder().baseUrl(BASE_URL).build();
        ObjectNode report = mapper.createObjectNode();
        report.put("gateway.readyToCreateCharges", gateway.canCreateCharges());

        String paymentId = UUID.randomUUID().toString();
        BigDecimal amount = new BigDecimal("30.90");

        PaymentGatewayResponse created = gateway.createPayment(new PaymentGatewayRequest(paymentId, amount));
        String orderId = created.providerTransactionId();
        report.put("create.acceptedWithoutPayer", true);
        report.put("create.checkoutUrlHost", URI.create(created.checkoutUrl()).getHost());
        report.put("create.expiresAtPresent", created.expiresAt() != null);

        PaymentGatewayResponse replay = gateway.createPayment(new PaymentGatewayRequest(paymentId, amount));
        report.put("idempotency.sameKeySameBody.sameOrder", orderId.equals(replay.providerTransactionId()));
        try {
            gateway.createPayment(new PaymentGatewayRequest(paymentId, new BigDecimal("31.90")));
            report.put("idempotency.sameKeyOtherBody.rejected", false);
        } catch (PaymentGatewayException ex) {
            report.put("idempotency.sameKeyOtherBody.rejected", true);
            report.put("idempotency.sameKeyOtherBody.exception", ex.getClass().getSimpleName());
        }

        JsonNode order = mapper.readTree(raw.get().uri("/v1/orders/{id}", orderId)
                .header("Authorization", "Bearer " + token).retrieve().body(String.class));
        report.put("fetch.status", order.path("status").asText(""));
        report.put("fetch.statusDetail", order.path("status_detail").asText(""));
        report.put("fetch.currencyPresent", order.hasNonNull("currency"));
        report.put("fetch.currency", order.path("currency").asText(""));
        report.put("fetch.checkoutUrlPresent", order.hasNonNull("checkout_url"));
        report.put("fetch.payerPresent", order.hasNonNull("payer"));
        PaymentGatewayStatus fetched = gateway.fetchPayment(orderId);
        report.put("fetch.externalReferenceMatchesPaymentId", paymentId.equals(fetched.externalReference()));
        report.put("fetch.amountMatches", fetched.amount() != null && amount.compareTo(fetched.amount()) == 0);
        report.put("fetch.mappedState", String.valueOf(fetched.state()));

        recordPaymentTypeCoverage(raw, token, report);

        try {
            report.put("cancel.mappedState", String.valueOf(gateway.cancelPayment(orderId).state()));
        } catch (PaymentGatewayException ex) {
            report.put("cancel.failure", ex.getClass().getSimpleName());
        }

        ArrayNode manual = report.putArray("manualChecklist");
        manual.add("Abrir o checkout_url com um comprador de TESTE e anotar se o Mercado Pago pede e-mail ou login");
        manual.add("Confirmar quais meios de pagamento aparecem (esperado: somente PIX)");
        manual.add("Concluir o PIX de teste e anotar o status final da order e da transação, o payment_method e se "
                + "paid_amount (transação) e total_paid_amount (order) vêm na order paga e com o valor exato");
        manual.add("Se existirem outros ids de bank_transfer além de pix (ver paymentTypes.bankTransferIdsOtherThanPix), "
                + "conferir se aparecem no checkout e, se aparecerem, configurar app.mercadopago.checkout.not-allowed-ids");
        manual.add("Conferir o retorno ao Customer App (success_url, pending_url e failure_url) e os parâmetros enviados");
        manual.add("Conferir o tópico e o formato da notificação de order recebida pelo webhook");

        Path out = Path.of("target", "mp-checkout-pro-contract-report.json");
        Files.createDirectories(out.getParent());
        Files.writeString(out, mapper.writerWithDefaultPrettyPrinter().writeValueAsString(report));
        assertThat(report.get("create.acceptedWithoutPayer").asBoolean()).isTrue();
    }

    private void recordPaymentTypeCoverage(RestClient raw, String token, ObjectNode report) throws Exception {
        JsonNode methods = mapper.readTree(raw.get().uri("/v1/payment_methods")
                .header("Authorization", "Bearer " + token).retrieve().body(String.class));
        Set<String> excluded = new HashSet<>(Arrays.asList(CheckoutProFixtures.NOT_ALLOWED_TYPES.split(",")));
        Set<String> types = new HashSet<>();
        boolean pixIsBankTransfer = false;
        for (JsonNode method : methods) {
            String type = method.path("payment_type_id").asText("");
            types.add(type);
            if ("pix".equals(method.path("id").asText())) {
                pixIsBankTransfer = "bank_transfer".equals(type);
            }
        }
        Set<String> notExcluded = new HashSet<>(types);
        notExcluded.removeAll(excluded);
        ArrayNode allTypes = report.putArray("paymentTypes.presentInAccount");
        types.stream().sorted().forEach(allTypes::add);
        report.put("paymentTypes.walletExistsInAccount", types.contains("wallet"));
        report.put("paymentTypes.digitalWalletExistsInAccount", types.contains("digital_wallet"));
        ArrayNode otherBankTransfers = report.putArray("paymentTypes.bankTransferIdsOtherThanPix");
        for (JsonNode method : methods) {
            if ("bank_transfer".equals(method.path("payment_type_id").asText()) && !"pix".equals(method.path("id").asText())) {
                otherBankTransfers.add(method.path("id").asText());
            }
        }
        ArrayNode left = report.putArray("paymentTypes.notExcludedByTheConfiguredList");
        notExcluded.stream().sorted().forEach(left::add);
        report.put("paymentTypes.pixIsBankTransfer", pixIsBankTransfer);
        report.put("paymentTypes.onlyBankTransferRemains", notExcluded.equals(Set.of("bank_transfer")));
    }
}
