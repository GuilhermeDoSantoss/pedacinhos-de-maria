package com.pedacinhodemaria.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;

import java.net.http.HttpClient;
import java.time.Duration;

/**
 * Fábrica de requisições com timeouts de conexão e de leitura explícitos para as chamadas ao Mercado Pago. Sem
 * eles, uma conexão lenta ou travada prenderia a thread da requisição, e a posse da reserva, indefinidamente.
 *
 * <p>O MercadoPagoPaymentGateway recebe esta fábrica e a aplica ao RestClient.Builder que ele usa. Os testes do
 * gateway constroem o adapter sem ela, para que o request factory de MockRestServiceServer nunca seja
 * substituído.
 *
 * <p>Ativa somente com app.payment.provider=mercadopago, igual ao gateway.
 */
@Configuration
@ConditionalOnProperty(name = "app.payment.provider", havingValue = "mercadopago")
public class MercadoPagoRestClientConfig {

    @Bean
    public ClientHttpRequestFactory mercadoPagoRequestFactory(
            @Value("${app.mercadopago.connect-timeout-ms:5000}") long connectTimeoutMs,
            @Value("${app.mercadopago.read-timeout-ms:10000}") long readTimeoutMs) {
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofMillis(connectTimeoutMs)).build());
        requestFactory.setReadTimeout(Duration.ofMillis(readTimeoutMs));
        return requestFactory;
    }
}