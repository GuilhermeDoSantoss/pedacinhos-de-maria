package com.pedacinhodemaria.config;

import com.pedacinhodemaria.testsupport.http.MutableClock;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** S38 P4.1 — faixa reservada de contas que autenticaram há pouco: TTL e capacidade estrita. */
class RecentSuccessRegistryTest {

    private final MutableClock clock = new MutableClock();

    @Test
    void identidadeDesconhecidaNaoEstaNoConjunto() {
        assertThat(new RecentSuccessRegistry(clock, Duration.ofHours(24), 10).contains("a@x.com")).isFalse();
    }

    @Test
    void identidadeRegistradaEstaNoConjuntoAteOTtlEExpiraDepois() {
        RecentSuccessRegistry registry = new RecentSuccessRegistry(clock, Duration.ofHours(24), 10);
        registry.record("a@x.com");

        clock.advance(Duration.ofHours(23));
        assertThat(registry.contains("a@x.com")).isTrue();

        clock.advance(Duration.ofHours(1));
        assertThat(registry.contains("a@x.com")).isFalse();
    }

    @Test
    void novoRegistroRenovaOTtl() {
        RecentSuccessRegistry registry = new RecentSuccessRegistry(clock, Duration.ofHours(24), 10);
        registry.record("a@x.com");
        clock.advance(Duration.ofHours(20));
        registry.record("a@x.com");

        clock.advance(Duration.ofHours(20));

        assertThat(registry.contains("a@x.com")).isTrue();
        assertThat(registry.size()).isEqualTo(1);
    }

    @Test
    void comOConjuntoCheioDeEntradasVivasANovaEIgnoradaSemExcederACapacidade() {
        RecentSuccessRegistry registry = new RecentSuccessRegistry(clock, Duration.ofHours(24), 2);
        registry.record("a@x.com");
        registry.record("b@x.com");

        registry.record("c@x.com");

        assertThat(registry.size()).isEqualTo(2);
        assertThat(registry.contains("c@x.com")).isFalse();
        assertThat(registry.contains("a@x.com")).isTrue();
    }

    @Test
    void entradasVencidasLiberamVagaQuandoOConjuntoEnche() {
        RecentSuccessRegistry registry = new RecentSuccessRegistry(clock, Duration.ofHours(1), 2);
        registry.record("a@x.com");
        registry.record("b@x.com");

        clock.advance(Duration.ofHours(2));
        registry.record("c@x.com");

        assertThat(registry.contains("c@x.com")).isTrue();
        assertThat(registry.size()).isLessThanOrEqualTo(2);
    }

    @Test
    void capacidadeEEstritaSobRegistrosConcorrentesDeIdentidadesDistintas() throws Exception {
        for (int round = 0; round < 100; round++) {
            RecentSuccessRegistry registry = new RecentSuccessRegistry(clock, Duration.ofHours(24), 5);
            ExecutorService pool = Executors.newFixedThreadPool(64);
            CountDownLatch start = new CountDownLatch(1);
            List<Future<?>> futures = new ArrayList<>();
            try {
                for (int i = 0; i < 64; i++) {
                    String identity = "user-" + i + "@x.com";
                    futures.add(pool.submit(() -> {
                        start.await();
                        registry.record(identity);
                        return null;
                    }));
                }
                start.countDown();
                for (Future<?> future : futures) {
                    future.get();
                }
            } finally {
                pool.shutdownNow();
            }

            assertThat(registry.size()).as("rodada %d", round).isEqualTo(5);
        }
    }

    @Test
    void argumentosInvalidosSaoRecusados() {
        assertThatThrownBy(() -> new RecentSuccessRegistry(clock, Duration.ZERO, 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RecentSuccessRegistry(clock, Duration.ofHours(1), 0)).isInstanceOf(IllegalArgumentException.class);
    }
}
