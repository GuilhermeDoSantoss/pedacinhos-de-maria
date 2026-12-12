package com.pedacinhodemaria.modules.payment.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.domain.PaymentMode;
import com.pedacinhodemaria.modules.order.repository.OrderRepository;
import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.domain.PaymentStatus;
import com.pedacinhodemaria.modules.payment.dto.PaymentResponse;
import com.pedacinhodemaria.modules.payment.gateway.OpenPixPaymentGateway;
import com.pedacinhodemaria.modules.payment.gateway.PaymentGatewayAuthenticationException;
import com.pedacinhodemaria.modules.payment.mapper.PaymentMapper;
import com.pedacinhodemaria.modules.payment.repository.PaymentRepository;
import com.pedacinhodemaria.modules.payment.support.InMemoryPaymentReservationRepository;
import com.pedacinhodemaria.modules.payment.support.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withUnauthorizedRequest;

/**
 * Teste de componente: CreatePaymentUseCase colaborando com a instância REAL de OpenPixPaymentGateway (não um
 * mock de PaymentGateway). Repositórios e mapper são dublês; o HTTP do gateway é isolado por
 * MockRestServiceServer. Nenhuma chamada real à OpenPix acontece aqui.
 */
class CreatePaymentUseCaseOpenPixGatewayTest {

    private static final String ORDER_CODE = "PM-7X2K9";
    private static final String BASE_URL = "https://api.woovi-sandbox.com";
    private static final String CREATE_URL = BASE_URL + "/api/v1/charge?return_existing=true";
    private static final String BR_CODE = "00020101021226950014br.gov.bcb.pix2573api.openpix.com.br/api/testaccount/qr/v1/"
            + "FICTICIO0000000000000000000000005204000053039865406042.505802BR5914PEDACINHO_TEST6009Sao_Paulo6304ABCD";

    private InMemoryPaymentReservationRepository reservations;
    private MockRestServiceServer mockServer;
    private CreatePaymentUseCase useCase;

    @BeforeEach
    void setUp() {
        OrderRepository orderRepository = mock(OrderRepository.class);
        PaymentRepository paymentRepository = mock(PaymentRepository.class);
        PaymentMapper paymentMapper = mock(PaymentMapper.class);

        RestClient.Builder builder = RestClient.builder();
        mockServer = MockRestServiceServer.bindTo(builder).build();
        OpenPixPaymentGateway realGateway = new OpenPixPaymentGateway(builder, BASE_URL, "app-id-ficticio");

        reservations = new InMemoryPaymentReservationRepository();
        MutableClock clock = new MutableClock(Instant.now());
        PaymentCreationPolicy policy = new PaymentCreationPolicy(Duration.ofSeconds(45), Duration.ZERO);
        PaymentChargeCreator chargeCreator = new PaymentChargeCreator(reservations, realGateway,
                new OrphanChargeNeutralizer(realGateway, reservations, clock), policy, clock, () -> true);
        useCase = new CreatePaymentUseCase(orderRepository, paymentRepository, paymentMapper,
                mock(PaymentReconciliationService.class), chargeCreator);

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
    void theChargeIsPersistedWithTheCopyAndPasteCodeAndNoCheckoutAddress() {
        mockServer.expect(requestTo(CREATE_URL)).andRespond(echoingActiveCharge(expiryIn(5)));

        useCase.execute(ORDER_CODE);

        Payment saved = savedPayment();
        assertThat(saved.getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(saved.getCopyPaste()).isEqualTo(BR_CODE);
        assertThat(saved.getCheckoutUrl()).as("nunca há redirecionamento").isNull();
        assertThat(saved.getQrCode()).isNull();
        assertThat(saved.getProvider()).as("vem do gateway realmente ativo").isEqualTo("OPENPIX");
        assertThat(saved.getProviderTransactionId()).as("a referência na OpenPix é o próprio paymentId")
                .isEqualTo(saved.getPaymentId());
        mockServer.verify();
    }

    @Test
    void theRequestCarriesTheRuntimePaymentIdAndTheOrderValueInCents() throws Exception {
        JsonNode[] sent = new JsonNode[1];
        mockServer.expect(requestTo(CREATE_URL))
                .andExpect(request -> sent[0] = new ObjectMapper().readTree(((MockClientHttpRequest) request).getBodyAsString()))
                .andRespond(echoingActiveCharge(expiryIn(5)));

        useCase.execute(ORDER_CODE);

        assertThat(sent[0].path("correlationID").asText()).isNotBlank().isEqualTo(savedPayment().getPaymentId());
        assertThat(sent[0].path("value").asLong()).as("R$ 42,50, o total do pedido, em centavos").isEqualTo(4250L);
        assertThat(sent[0].has("customer")).as("nenhum dado do comprador é enviado").isFalse();
        mockServer.verify();
    }

    @Test
    void theCustomerDeadlineIsFiveMinutesEvenIfTheProviderChargeLastsLonger() {
        Instant providerExpiry = expiryIn(30);
        mockServer.expect(requestTo(CREATE_URL)).andRespond(echoingActiveCharge(providerExpiry));

        useCase.execute(ORDER_CODE);

        Payment saved = savedPayment();
        assertThat(Duration.between(saved.getReadyAt(), saved.getExpiresAt())).isEqualTo(Duration.ofMinutes(5));
        assertThat(saved.getExpiresAt()).isBefore(providerExpiry);
    }

    @Test
    void aProviderExpiryShorterThanFiveMinutesIsKeptExactly() {
        Instant providerExpiry = expiryIn(2);
        mockServer.expect(requestTo(CREATE_URL)).andRespond(echoingActiveCharge(providerExpiry));

        useCase.execute(ORDER_CODE);

        assertThat(savedPayment().getExpiresAt()).isEqualTo(providerExpiry);
    }

    @Test
    void aGatewayFailureIsNotSwallowedAndTheReservationStaysOpenWithoutAnotherAttempt() {
        mockServer.expect(requestTo(CREATE_URL)).andRespond(withUnauthorizedRequest());

        assertThatThrownBy(() -> useCase.execute(ORDER_CODE))
                .isInstanceOf(PaymentGatewayAuthenticationException.class);

        // A reserva já existia antes da chamada e a falha não prova ausência de cobrança: segue CREATED.
        assertThat(savedPayment().getStatus()).isEqualTo(PaymentStatus.CREATED);
        assertThat(savedPayment().getProviderTransactionId()).isNull();
        assertThat(savedPayment().getCopyPaste()).isNull();
    }

    private Payment savedPayment() {
        assertThat(reservations.all()).hasSize(1);
        return reservations.all().get(0);
    }

    private Instant expiryIn(long minutes) {
        return Instant.now().plus(minutes, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.MILLIS);
    }

    /** Responde como o provedor: devolve a mesma referência e o mesmo valor que recebeu, com a cobrança ativa. */
    private ResponseCreator echoingActiveCharge(Instant expiresDate) {
        return request -> {
            JsonNode sent = new ObjectMapper().readTree(((MockClientHttpRequest) request).getBodyAsString());
            String body = "{\"charge\":{\"status\":\"ACTIVE\",\"value\":" + sent.path("value").asLong()
                    + ",\"correlationID\":\"" + sent.path("correlationID").asText() + "\",\"brCode\":\"" + BR_CODE
                    + "\",\"expiresDate\":\"" + expiresDate + "\"}}";
            return withSuccess(body, MediaType.APPLICATION_JSON).createResponse(request);
        };
    }
}
