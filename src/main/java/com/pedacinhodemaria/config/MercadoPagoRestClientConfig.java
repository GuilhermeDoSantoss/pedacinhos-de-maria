package com.pedacinhodemaria.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;

/**
 * Constrói o RestClient usado por MercadoPagoPaymentGateway, com timeouts
 * explícitos de conexão/leitura — sem isso, uma conexão lenta/travada com
 * o Mercado Pago prenderia a thread da requisição indefinidamente.
 *
 * Mantido como @Bean separado, não construído dentro do próprio
 * MercadoPagoPaymentGateway, de propósito: isso permite que os testes do
 * gateway injetem um RestClient construído a partir de
 * MockRestServiceServer.bindTo(...) diretamente, sem que a configuração de
 * timeout desta classe jamais substitua o request factory de mock usado
 * nos testes — os dois caminhos de construção do RestClient nunca se tocam.
 *
 * @ConditionalOnProperty idêntico ao de MercadoPagoPaymentGateway — este
 * bean só é construído (e os timeouts abaixo só passam a valer) quando
 * app.payment.provider=mercadopago está ativo.
 */
@Configuration
@ConditionalOnProperty(name = "app.payment.provider", havingValue = "mercadopago")
public class MercadoPagoRestClientConfig {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(10);

    @Bean
    public RestClient mercadoPagoRestClient(RestClient.Builder restClientBuilder,
                                             @Value("${app.mercadopago.base-url}") String baseUrl) {
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build());
        requestFactory.setReadTimeout(READ_TIMEOUT);

        return restClientBuilder.baseUrl(baseUrl).requestFactory(requestFactory).build();
    }
}