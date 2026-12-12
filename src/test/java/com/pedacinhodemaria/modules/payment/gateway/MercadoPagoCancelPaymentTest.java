package com.pedacinhodemaria.modules.payment.gateway;

import com.pedacinhodemaria.modules.payment.domain.PaymentEventType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.net.SocketTimeoutException;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withRawStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * Cancelamento (POST /v1/orders/{id}/cancel). Contrato protegido aqui: o estado devolvido é sempre o da
 * consulta seguinte; só o 409 é absorvido (e seguido de consulta); qualquer outra falha propaga SEM consultar,
 * porque sem confirmação a cobrança deve continuar sendo tratada como pagável.
 *
 * Sem HTTP real: MockRestServiceServer. Se o adapter fizesse uma consulta não esperada, o servidor simulado
 * falharia o teste, o que prova a ausência da consulta nos cenários "sem consultar".
 */
class MercadoPagoCancelPaymentTest {

    private static final String BASE_URL = "https://api.mercadopago.com";
    private static final String CANCEL_URL = BASE_URL + "/v1/orders/ORD1/cancel";
    private static final String ORDER_URL = BASE_URL + "/v1/orders/ORD1";
    private static final String TOKEN = "test-access-token";
    private static final String SENSITIVE_BODY = "corpo-sensivel-do-provedor";

    private MockRestServiceServer server;
    private MercadoPagoPaymentGateway gateway;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        gateway = new MercadoPagoPaymentGateway(builder, BASE_URL, TOKEN);
    }

    private void expectCancelRequest(org.springframework.test.web.client.ResponseCreator response) {
        server.expect(requestTo(CANCEL_URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer " + TOKEN))
                .andExpect(header("X-Idempotency-Key", "cancel-ORD1"))
                .andRespond(response);
    }

    /**
     * Order do Checkout Pro como o provedor a devolve: a transação acompanha o estado da order e, quando a order
     * está paga, é um PIX creditado com o valor pago igual ao da order (a evidência que a aprovação exige).
     */
    private void expectFetch(String status, String detail) {
        boolean paid = "processed".equals(status) && "accredited".equals(detail);
        expectFetch(CheckoutProFixtures.fetched(status, detail, status, detail, "pix", "bank_transfer",
                paid ? "30.90" : null), paid);
    }

    private void expectFetch(Map<String, Object> order, boolean withTotalPaid) {
        order.put("id", "ORD1");
        order.put("external_reference", "p1");
        if (withTotalPaid) {
            order.put("total_paid_amount", "30.90");
        }
        server.expect(requestTo(ORDER_URL))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(CheckoutProFixtures.json(order), MediaType.APPLICATION_JSON));
    }

    @Test
    void cancelamentoAceitoEhConfirmadoPelaConsultaAoProvedor() {
        expectCancelRequest(withSuccess());
        expectFetch("canceled", "canceled_by_payer");

        PaymentGatewayStatus result = gateway.cancelPayment("ORD1");

        assertThat(result.state()).isEqualTo(PaymentEventType.PAYMENT_CANCELLED);
        assertThat(result.providerTransactionId()).isEqualTo("ORD1");
        server.verify();
    }

    @ParameterizedTest(name = "409 no cancelamento + consulta {0}/{1} devolve {2}")
    @CsvSource({
            "processed, accredited, PAYMENT_APPROVED",
            "canceled, canceled_by_payer, PAYMENT_CANCELLED",
            "expired, expired, PAYMENT_EXPIRED",
    })
    void conflito409NoCancelamentoEhSeguidoDeConsultaQueDevolveOEstadoReal(
            String status, String detail, PaymentEventType expected) {
        expectCancelRequest(withStatus(HttpStatus.CONFLICT));
        expectFetch(status, detail);

        PaymentGatewayStatus result = gateway.cancelPayment("ORD1");

        // Pago durante o cancelamento continua sendo reconhecido como pago.
        assertThat(result.state()).isEqualTo(expected);
        server.verify();
    }

    @Test
    void conflito409SeguidoDeConsultaDeOrderPagaPorOutroMeioNaoEhAprovacao() {
        expectCancelRequest(withStatus(HttpStatus.CONFLICT));
        expectFetch(CheckoutProFixtures.fetched("processed", "accredited", "processed", "accredited",
                "visa", "credit_card", "30.90"), true);

        PaymentGatewayStatus result = gateway.cancelPayment("ORD1");

        assertThat(result.state()).isEqualTo(PaymentEventType.PROVIDER_ACCEPTED);
        server.verify();
    }

    @Test
    void conflito409SeguidoDeConsultaIndisponivelPropagaAFalha() {
        expectCancelRequest(withStatus(HttpStatus.CONFLICT));
        server.expect(requestTo(ORDER_URL)).andRespond(withRawStatus(503));

        assertThatThrownBy(() -> gateway.cancelPayment("ORD1"))
                .isInstanceOf(PaymentGatewayUnavailableException.class);
        server.verify();
    }

    @ParameterizedTest(name = "HTTP {0} no cancelamento é ambíguo e não dispara consulta")
    @ValueSource(ints = {402, 408, 418, 423, 425, 500, 503})
    void resultadoAmbiguoNoCancelamentoPropagaSemConsultar(int status) {
        expectCancelRequest(withRawStatus(status));

        assertThatThrownBy(() -> gateway.cancelPayment("ORD1"))
                .isInstanceOf(PaymentGatewayUnavailableException.class)
                .hasMessageNotContaining(TOKEN);
        server.verify();
    }

    @Test
    void erro404NoCancelamentoPropagaComoValidationSemConsultar() {
        expectCancelRequest(withStatus(HttpStatus.NOT_FOUND));

        assertThatThrownBy(() -> gateway.cancelPayment("ORD1"))
                .isInstanceOf(PaymentGatewayValidationException.class);
        server.verify();
    }

    @Test
    void limiteDeRequisicoesNoCancelamentoPropagaSemConsultar() {
        expectCancelRequest(withStatus(HttpStatus.TOO_MANY_REQUESTS));

        assertThatThrownBy(() -> gateway.cancelPayment("ORD1"))
                .isInstanceOf(PaymentGatewayRateLimitException.class);
        server.verify();
    }

    @Test
    void falhaDeAutenticacaoNoCancelamentoPropagaSemConsultar() {
        expectCancelRequest(withStatus(HttpStatus.UNAUTHORIZED));

        assertThatThrownBy(() -> gateway.cancelPayment("ORD1"))
                .isInstanceOf(PaymentGatewayAuthenticationException.class)
                .hasMessageNotContaining(TOKEN);
        server.verify();
    }

    @Test
    void timeoutDeLeituraSimuladoNoCancelamentoPropagaSemConsultar() {
        server.expect(requestTo(CANCEL_URL))
                .andRespond(request -> {
                    throw new SocketTimeoutException("read timed out");
                });

        assertThatThrownBy(() -> gateway.cancelPayment("ORD1"))
                .isInstanceOf(PaymentGatewayUnavailableException.class);
        server.verify();
    }

    @Test
    void mensagemDeErroDoCancelamentoNuncaContemTokenNemCorpoDaResposta() {
        expectCancelRequest(withRawStatus(418).body(SENSITIVE_BODY));

        assertThatThrownBy(() -> gateway.cancelPayment("ORD1"))
                .hasMessageNotContaining(TOKEN)
                .hasMessageNotContaining(SENSITIVE_BODY);
    }
}