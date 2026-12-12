package com.pedacinhodemaria.config;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.net.InetSocketAddress;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Servidor local (JDK) que aceita a conexão e nunca responde: prova que o
 * read timeout encerra a chamada, sem internet e sem provedor real.
 */
class RestClientTimeoutConfigTest {

    @Test
    void readTimeoutEncerraChamadaQueNuncaResponde() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try {
                Thread.sleep(5_000);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        server.start();

        try {
            RestClient.Builder builder = RestClient.builder();
            RestClientTimeoutConfig.timeoutCustomizer(Duration.ofSeconds(1), Duration.ofSeconds(1)).customize(builder);
            RestClient client = builder.baseUrl("http://127.0.0.1:" + server.getAddress().getPort()).build();

            long start = System.nanoTime();
            assertThatThrownBy(() -> client.get().uri("/").retrieve().body(String.class))
                    .isInstanceOf(ResourceAccessException.class);

            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(4));
        } finally {
            server.stop(0);
        }
    }
}