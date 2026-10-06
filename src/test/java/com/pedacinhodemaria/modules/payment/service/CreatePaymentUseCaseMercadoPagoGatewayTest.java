// CAMINHO: src/test/java/com/pedacinhodemaria/modules/payment/service/CreatePaymentUseCaseMercadoPagoGatewayTest.java
package com.pedacinhodemaria.modules.payment.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.repository.OrderRepository;
import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.dto.PaymentResponse;
import com.pedacinhodemaria.modules.payment.gateway.MercadoPagoPaymentGateway;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayAuthenticationException;
import com.pedacinhodemaria.modules.payment.mapper.PaymentMapper;
import com.pedacinhodemaria.modules.payment.repository.PaymentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withUnauthorizedRequest;

/**
 * Renomeado de "...IntegrationTest" para "...GatewayTest": não há Mongo
 * real, HTTP real nem container Spring aqui — é um teste de componente
 * (CreatePaymentUseCase colaborando com a instância REAL de
 * MercadoPagoPaymentGateway, não um mock de PaymentGateway), com
 * OrderRepository/PaymentRepository/PaymentMapper mockados e o HTTP do
 * gateway isolado via MockRestServiceServer. "IntegrationTest" exagerava o
 * nível de integração real exercitado (achado do code review da Fase 3.3).
 *
 * Nenhuma chamada real ao Mercado Pago acontece em nenhum destes testes.
 */
class CreatePaymentUseCaseMercadoPagoGatewayTest {

    private static final String ORDER_CODE = "PM-7X2K9";
    private static final String BASE_URL = "https://api.mercadopago.com";
    private static final String TOKEN = "test-access-token";

    private OrderRepository orderRepository;
    private PaymentRepository paymentRepository;
    private PaymentMapper paymentMapper;
    private MockRestServiceServer mockServer;
    private CreatePaymentUseCase useCase;

    @BeforeEach
    void setUp() {
        orderRepository = mock(OrderRepository.class);
        paymentRepository = mock(PaymentRepository.class);
        paymentMapper = mock(PaymentMapper.class);

        RestClient.Builder builder = RestClient.builder();
        mockServer = MockRestServiceServer.bindTo(builder).build();
        RestClient restClient = builder.baseUrl(BASE_URL).build();
        MercadoPagoPaymentGateway realGateway = new MercadoPagoPaymentGateway(restClient, TOKEN);

        useCase = new CreatePaymentUseCase(orderRepository, paymentRepository, realGateway, paymentMapper);

        Order order = Order.builder()
                .orderCode(ORDER_CODE)
                .totalPrice(new BigDecimal("42.50"))
                .build();
        when(orderRepository.findByOrderCode(ORDER_CODE)).thenReturn(Optional.of(order));
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc(ORDER_CODE)).thenReturn(List.of());
        when(paymentRepository.save(any(Payment.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(paymentMapper.toResponse(any(Payment.class))).thenAnswer(invocation -> {
            Payment p = invocation.getArgument(0);
            return new PaymentResponse(p.getPaymentId(), p.getOrderCode(), p.getPaymentMethod(), p.getAmount(),
                    p.getStatus(), p.getQrCode(), p.getCopyPaste(), p.isReviewRequired(),
                    p.getExpiresAt(), p.getCreatedAt());
        });
    }

    @Test
    void criaPagamentoComMercadoPagoPaymentGatewayRealEMapeiaDiretamenteOsCamposNoPaymentPersistido() {
        mockServer.expect(requestTo(BASE_URL + "/v1/orders"))
                .andRespond(withSuccess(successResponseBody(), MediaType.APPLICATION_JSON));

        useCase.execute(ORDER_CODE);

        var captor = org.mockito.ArgumentCaptor.forClass(Payment.class);
        verify(paymentRepository).save(captor.capture());
        Payment saved = captor.getValue();

        // Verificado diretamente no Payment persistido, não através do
        // PaymentMapper mockado — evita testar a fidelidade do próprio
        // mock em vez do mapeamento real feito por CreatePaymentUseCase.
        assertThat(saved.getProviderTransactionId()).isEqualTo("ORD01example");
        assertThat(saved.getQrCode()).isEqualTo("00020126copiaecola");
        assertThat(saved.getCopyPaste()).isEqualTo("00020126copiaecola");
        assertThat(saved.getExpiresAt()).isNotNull();
        assertThat(saved.getPaymentId()).isNotBlank();
        assertThat(saved.getProviderTransactionId()).isNotEqualTo(saved.getPaymentId());

        mockServer.verify();
    }

    @Test
    void paymentProviderRefleteOProviderNameDoGatewayAtivo() {
        mockServer.expect(requestTo(BASE_URL + "/v1/orders"))
                .andRespond(withSuccess(successResponseBody(), MediaType.APPLICATION_JSON));

        useCase.execute(ORDER_CODE);

        var captor = org.mockito.ArgumentCaptor.forClass(Payment.class);
        verify(paymentRepository).save(captor.capture());

        // Prova da correção da pendência: provider vem de
        // paymentGateway.providerName(), não de uma constante fixa
        // independente de qual gateway está realmente ativo.
        assertThat(captor.getValue().getProvider()).isEqualTo("MERCADOPAGO");
    }

    /**
     * Correção da lacuna encontrada no code review da Fase 3.3: o teste
     * anterior afirmava, só em comentário, que X-Idempotency-Key e
     * external_reference usavam o paymentId real — sem nenhuma verificação
     * que de fato provasse isso. Como o paymentId é gerado em runtime
     * (UUID.randomUUID() dentro de CreatePaymentUseCase), não dá para
     * conhecê-lo antes de montar a expectativa do mock — por isso o valor
     * é CAPTURADO da requisição HTTP real (header e corpo) enquanto ela
     * acontece, e só comparado depois contra o paymentId efetivamente
     * persistido. Isto detecta uma regressão real (ex.: se alguém trocar
     * o valor usado como X-Idempotency-Key no adapter), diferente da
     * versão anterior, que passaria de qualquer forma.
     */
    @Test
    void xIdempotencyKeyEExternalReferenceUsamORealPaymentIdGeradoEmRuntime() throws Exception {
        AtomicReference<String> capturedIdempotencyKey = new AtomicReference<>();
        AtomicReference<String> capturedExternalReference = new AtomicReference<>();

        mockServer.expect(requestTo(BASE_URL + "/v1/orders"))
                .andExpect(request -> {
                    capturedIdempotencyKey.set(request.getHeaders().getFirst("X-Idempotency-Key"));
                    String body = ((MockClientHttpRequest) request).getBodyAsString();
                    JsonNode json = new ObjectMapper().readTree(body);
                    capturedExternalReference.set(json.path("external_reference").asText(null));
                })
                .andRespond(withSuccess(successResponseBody(), MediaType.APPLICATION_JSON));

        useCase.execute(ORDER_CODE);

        var captor = org.mockito.ArgumentCaptor.forClass(Payment.class);
        verify(paymentRepository).save(captor.capture());
        String persistedPaymentId = captor.getValue().getPaymentId();

        assertThat(capturedIdempotencyKey.get()).isNotBlank();
        assertThat(capturedExternalReference.get()).isNotBlank();
        assertThat(capturedIdempotencyKey.get()).isEqualTo(persistedPaymentId);
        assertThat(capturedExternalReference.get()).isEqualTo(persistedPaymentId);

        mockServer.verify();
    }

    /**
     * Uma única subclasse de PaymentGatewayException basta aqui:
     * CreatePaymentUseCase não tem nenhum try/catch em volta da chamada ao
     * gateway, então a propagação é idêntica para qualquer subtipo —
     * Authentication/Validation/Conflict/RateLimit/Unavailable não passam
     * por nenhum branch de código diferente dentro deste use case. Testar
     * as cinco seria redundante; a cobertura por subtipo já existe em
     * MercadoPagoPaymentGatewayTest (Fase 3.2), onde cada mapeamento HTTP→
     * exceção de fato acontece.
     */
    @Test
    void naoConverteNemEngoleExcecaoDoGateway() {
        mockServer.expect(requestTo(BASE_URL + "/v1/orders")).andRespond(withUnauthorizedRequest());

        assertThatThrownBy(() -> useCase.execute(ORDER_CODE))
                .isInstanceOf(PaymentGatewayAuthenticationException.class);

        verify(paymentRepository, never()).save(any(Payment.class));
    }

    private String successResponseBody() {
        return """
                {
                  "id": "ORD01example",
                  "transactions": {
                    "payments": [
                      {
                        "id": "PAY01example",
                        "payment_method": {
                          "qr_code": "00020126copiaecola"
                        }
                      }
                    ]
                  }
                }
                """;
    }
}