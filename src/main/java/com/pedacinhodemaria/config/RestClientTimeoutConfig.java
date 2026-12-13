package com.pedacinhodemaria.config;

import org.springframework.boot.web.client.RestClientCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;

import java.net.http.HttpClient;
import java.time.Duration;

/**
 * Timeouts para todo RestClient criado a partir do builder auto-configurado
 * do Spring Boot (WhatsApp; o OpenPixPaymentGateway define os seus próprios). Sem isto, uma
 * chamada externa travada prenderia a thread da requisição indefinidamente.
 *
 * Aplicado ao builder auto-configurado (não dentro do gateway) para não
 * sobrescrever o request factory que os testes ligam via MockRestServiceServer.
 * Consequência: qualquer novo RestClient do projeto herda estes limites.
 */
@Configuration
public class RestClientTimeoutConfig {

    static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    static final Duration READ_TIMEOUT = Duration.ofSeconds(10);

    @Bean
    RestClientCustomizer restClientTimeoutCustomizer() {
        return timeoutCustomizer(CONNECT_TIMEOUT, READ_TIMEOUT);
    }

    static RestClientCustomizer timeoutCustomizer(Duration connectTimeout, Duration readTimeout) {
        return builder -> {
            JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(
                    HttpClient.newBuilder().connectTimeout(connectTimeout).build());
            requestFactory.setReadTimeout(readTimeout);
            builder.requestFactory(requestFactory);
        };
    }
}