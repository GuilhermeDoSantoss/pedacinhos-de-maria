package com.pedacinhodemaria.modules.payment.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.domain.PaymentMode;
import com.pedacinhodemaria.modules.order.repository.OrderRepository;
import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.dto.PaymentResponse;
import com.pedacinhodemaria.modules.payment.gateway.CheckoutProFixtures;
import com.pedacinhodemaria.modules.payment.gateway.MercadoPagoPaymentGateway;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayAuthenticationException;
import com.pedacinhodemaria.modules.payment.mapper.PaymentMapper;
import com.pedacinhodemaria.modules.payment.repository.PaymentRepository;
import com.pedacinhodemaria.modules.payment.support.InMemoryPaymentReservationRepository;
import com.pedacinhodemaria.modules.payment.support.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.Map;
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
 * Teste de componente: CreatePaymentUseCase colaborando com a instância REAL
 * de MercadoPagoPaymentGateway (não um mock de PaymentGateway). Repositórios
 * e mapper são mockados; o HTTP do gateway é isolado via
 * MockRestServiceServer. Nenhuma chamada real ao Mercado Pago acontece aqui.
 */
class CreatePaymentUseCaseMercadoPagoGatewayTest {

    private static final String ORDER_CODE = "PM-7X2K9";
    private static final String BASE_URL = "https://api.mercadopago.com";
    private static final String TOKEN = "test-access-token";

    private OrderRepository orderRepository;
    private PaymentRepository paymentRepository;
    private PaymentMapper paymentMapper;
    private InMemoryPaymentReservationRepository reservations;
    private MutableClock clock;
    private MockRestServiceServer mockServer;
    private CreatePaymentUseCase useCase;

    @BeforeEach
    void setUp() {
        orderRepository = mock(OrderRepository.class);
        paymentRepository = mock(PaymentRepository.class);
        paymentMapper = mock(PaymentMapper.class);

        RestClient.Builder builder = RestClient.builder();
        mockServer = MockRestServiceServer.bindTo(builder).build();
        // Construtor real: (RestClient.Builder, baseUrl, accessToken). O builder
        // já está ligado ao mock quando o construtor chama .baseUrl(...).build().
        MercadoPagoPaymentGateway realGateway = CheckoutProFixtures.gateway(builder, BASE_URL, TOKEN);

        reservations = new InMemoryPaymentReservationRepository();
        clock = new MutableClock(Instant.now());
        PaymentCreationPolicy policy = new PaymentCreationPolicy(Duration.ofSeconds(45), Duration.ZERO);
        PaymentChargeCreator chargeCreator = new PaymentChargeCreator(reservations, realGateway,
                new OrphanChargeNeutralizer(realGateway, reservations, clock), policy, clock, () -> true);
        useCase = new CreatePaymentUseCase(orderRepository, paymentRepository, paymentMapper,
                org.mockito.Mockito.mock(PaymentReconciliationService.class), chargeCreator);

        Order order = Order.builder()
                .orderCode(ORDER_CODE)
                .paymentMode(PaymentMode.ONLINE)
                .status(OrderStatus.PENDING_PAYMENT)
                .totalPrice(new BigDecimal("42.50"))
                .build();
        when(orderRepository.findByOrderCode(ORDER_CODE)).thenReturn(Optional.of(order));
        when(paymentRepository.findByOrderCodeOrderByCreatedAtDesc(ORDER_CODE)).thenReturn(List.of());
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
                .andRespond(echoingCreatedOrder(providerExpiryIn(30), 30));

        useCase.execute(ORDER_CODE);

        Payment saved = savedPayment();

        assertThat(saved.getProviderTransactionId()).isEqualTo("ORD01example");
        assertThat(saved.getCheckoutUrl()).isEqualTo(CheckoutProFixtures.CHECKOUT_URL);
        assertThat(saved.getCopyPaste()).isNull();
        assertThat(saved.getQrCode()).isNull();
        assertThat(saved.getPaymentId()).isNotBlank();
        assertThat(saved.getProviderTransactionId()).isNotEqualTo(saved.getPaymentId());

        mockServer.verify();
    }

    @Test
    void oPrazoDoClienteEhDeCincoMinutosMesmoQueOProvedorValhaTrintaMinutos() {
        Instant providerExpiry = providerExpiryIn(30);
        mockServer.expect(requestTo(BASE_URL + "/v1/orders"))
                .andRespond(echoingCreatedOrder(providerExpiry, 30));

        useCase.execute(ORDER_CODE);

        Payment saved = savedPayment();
        assertThat(Duration.between(saved.getReadyAt(), saved.getExpiresAt())).isEqualTo(Duration.ofMinutes(5));
        assertThat(saved.getExpiresAt()).isBefore(providerExpiry);

        mockServer.verify();
    }

    @Test
    void umVencimentoDoProvedorMenorQueCincoMinutosEhMapeadoExatamentePeloAdaptadorReal() {
        Instant providerExpiry = providerExpiryIn(2);
        mockServer.expect(requestTo(BASE_URL + "/v1/orders"))
                .andRespond(echoingCreatedOrder(providerExpiry, 2));

        useCase.execute(ORDER_CODE);

        assertThat(savedPayment().getExpiresAt()).isEqualTo(providerExpiry);

        mockServer.verify();
    }

    @Test
    void paymentProviderRefleteOProviderNameDoGatewayAtivo() {
        mockServer.expect(requestTo(BASE_URL + "/v1/orders"))
                .andRespond(echoingCreatedOrder(providerExpiryIn(30), 30));

        useCase.execute(ORDER_CODE);

        assertThat(savedPayment().getProvider()).isEqualTo("MERCADOPAGO");
    }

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
                .andRespond(echoingCreatedOrder(providerExpiryIn(30), 30));

        useCase.execute(ORDER_CODE);

        String persistedPaymentId = savedPayment().getPaymentId();

        assertThat(capturedIdempotencyKey.get()).isNotBlank();
        assertThat(capturedExternalReference.get()).isNotBlank();
        assertThat(capturedIdempotencyKey.get()).isEqualTo(persistedPaymentId);
        assertThat(capturedExternalReference.get()).isEqualTo(persistedPaymentId);

        mockServer.verify();
    }

    @Test
    void naoConverteNemEngoleExcecaoDoGateway() {
        mockServer.expect(requestTo(BASE_URL + "/v1/orders")).andRespond(withUnauthorizedRequest());

        assertThatThrownBy(() -> useCase.execute(ORDER_CODE))
                .isInstanceOf(PaymentGatewayAuthenticationException.class);

        // A reserva já existia antes da chamada e a falha não prova ausência de cobrança: segue CREATED, sem outra tentativa.
        assertThat(reservations.all()).hasSize(1);
        assertThat(savedPayment().getStatus()).isEqualTo(com.pedacinhodemaria.modules.payment.domain.PaymentStatus.CREATED);
        assertThat(savedPayment().getProviderTransactionId()).isNull();
    }

    private Payment savedPayment() {
        assertThat(reservations.all()).hasSize(1);
        return reservations.all().get(0);
    }

    /** Instante no futuro, em milissegundos: é a precisão que o provedor devolve e que o adaptador lê. */
    private Instant providerExpiryIn(long minutes) {
        return Instant.now().plus(minutes, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.MILLIS);
    }

    /**
     * Responde como o provedor: devolve a mesma referência externa e o mesmo valor que recebeu, o endereço do
     * checkout e uma validade que termina em providerExpiry.
     */
    private ResponseCreator echoingCreatedOrder(Instant providerExpiry, long validityMinutes) {
        return request -> {
            try {
                JsonNode sent = new ObjectMapper().readTree(((MockClientHttpRequest) request).getBodyAsString());
                Map<String, Object> order = CheckoutProFixtures.created();
                order.put("id", "ORD01example");
                order.put("external_reference", sent.path("external_reference").asText());
                order.put("total_amount", sent.path("total_amount").asText());
                order.put("created_date", providerExpiry.minus(validityMinutes, ChronoUnit.MINUTES).toString());
                order.put("expiration_time", Duration.ofMinutes(validityMinutes).toString());
                return withSuccess(CheckoutProFixtures.json(order), MediaType.APPLICATION_JSON).createResponse(request);
            } catch (Exception ex) {
                throw new IllegalStateException(ex);
            }
        };
    }
}
