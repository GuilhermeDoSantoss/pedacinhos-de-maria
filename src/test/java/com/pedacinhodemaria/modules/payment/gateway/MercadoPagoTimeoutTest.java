package com.pedacinhodemaria.modules.payment.gateway;

import com.pedacinhodemaria.config.MercadoPagoRestClientConfig;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.concurrent.Executors;

import static com.pedacinhodemaria.modules.payment.gateway.CheckoutProFixtures.NOT_ALLOWED_TYPES;
import static com.pedacinhodemaria.modules.payment.gateway.CheckoutProFixtures.PAYMENT_ID;
import static com.pedacinhodemaria.modules.payment.gateway.CheckoutProFixtures.RETURN_URL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Servidor HTTP real que aceita a conexão e nunca responde: com a fábrica de requisições configurada, a chamada
 * ao provedor termina em tempo limitado e vira resultado ambíguo (indisponível), em vez de prender a thread.
 */
class MercadoPagoTimeoutTest {

    private HttpServer server;
    private MercadoPagoPaymentGateway gateway;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try {
                Thread.sleep(10_000);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            exchange.close();
        });
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();

        ClientHttpRequestFactory factory = new MercadoPagoRestClientConfig().mercadoPagoRequestFactory(500, 300);
        DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
        beans.registerSingleton("mercadoPagoRequestFactory", factory);
        ObjectProvider<ClientHttpRequestFactory> provider = beans.getBeanProvider(ClientHttpRequestFactory.class);
        gateway = new MercadoPagoPaymentGateway(RestClient.builder(),
                "http://127.0.0.1:" + server.getAddress().getPort(), "token", RETURN_URL, NOT_ALLOWED_TYPES, provider);
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void aProviderThatNeverRespondsEndsTheQueryAsUnavailableWithinTheReadTimeout() {
        long start = System.nanoTime();

        assertThatThrownBy(() -> gateway.fetchPayment("ORD1")).isInstanceOf(PaymentGatewayUnavailableException.class);

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
    }

    @Test
    void aProviderThatNeverRespondsEndsTheCreationAsAnAmbiguousResultWithinTheReadTimeout() {
        long start = System.nanoTime();

        assertThatThrownBy(() -> gateway.createPayment(new PaymentGatewayRequest(PAYMENT_ID, new BigDecimal("30.90"))))
                .isInstanceOf(PaymentGatewayUnavailableException.class);

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
    }

    @Test
    void aProviderThatNeverRespondsEndsTheCancellationAsUnavailable() {
        assertThatThrownBy(() -> gateway.cancelPayment("ORD1")).isInstanceOf(PaymentGatewayUnavailableException.class);
    }
}
