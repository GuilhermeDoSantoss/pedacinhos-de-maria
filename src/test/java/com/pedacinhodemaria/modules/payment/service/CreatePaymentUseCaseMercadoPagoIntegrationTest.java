package com.pedacinhodemaria.modules.payment.service;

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
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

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

class CreatePaymentUseCaseMercadoPagoIntegrationTest {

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
    void criaPagamentoComMercadoPagoPaymentGatewayRealEMapeiaCorretamenteParaOPayment() {
        mockServer.expect(requestTo(BASE_URL + "/v1/orders"))
                .andRespond(withSuccess(successResponseBody(), MediaType.APPLICATION_JSON));

        PaymentResponse response = useCase.execute(ORDER_CODE);

        assertThat(response.qrCode()).isEqualTo("00020126copiaecola");
        assertThat(response.copyPaste()).isEqualTo("00020126copiaecola");

        ArgumentCaptor<Payment> captor = ArgumentCaptor.forClass(Payment.class);
        verify(paymentRepository).save(captor.capture());
        Payment saved = captor.getValue();

        assertThat(saved.getProviderTransactionId()).isEqualTo("ORD01example");
        assertThat(saved.getPaymentId()).isNotBlank();
        assertThat(saved.getProviderTransactionId()).isNotEqualTo(saved.getPaymentId());

        mockServer.verify();
    }

    @Test
    void oPaymentIdGeradoInternamenteEOUnicoIdentificadorDeNegocioDaOperacao() {
        mockServer.expect(requestTo(BASE_URL + "/v1/orders"))
                .andRespond(withSuccess(successResponseBody(), MediaType.APPLICATION_JSON));

        useCase.execute(ORDER_CODE);

        ArgumentCaptor<Payment> captor = ArgumentCaptor.forClass(Payment.class);
        verify(paymentRepository).save(captor.capture());
        assertThat(captor.getValue().getPaymentId()).isNotBlank();
        mockServer.verify();
    }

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