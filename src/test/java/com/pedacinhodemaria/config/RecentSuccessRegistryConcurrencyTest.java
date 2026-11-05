package com.pedacinhodemaria.config;

import com.pedacinhodemaria.testsupport.http.MutableClock;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

/** S38 P4.2 — a capacidade do registro também vale durante os registros, não só ao final. */
class RecentSuccessRegistryConcurrencyTest {

    @Test
    void capacidadeNuncaEExcedidaEmNenhumMomentoObservadoSobRegistrosConcorrentes() throws Exception {
        MutableClock clock = new MutableClock();
        for (int round = 0; round < 30; round++) {
            RecentSuccessRegistry registry = new RecentSuccessRegistry(clock, Duration.ofHours(24), 5);
            AtomicBoolean violated = new AtomicBoolean();
            ExecutorService pool = Executors.newFixedThreadPool(64);
            List<Future<?>> futures = new ArrayList<>();
            try {
                for (int i = 0; i < 5_000; i++) {
                    String identity = "user-" + (i % 100) + "@x.com";
                    futures.add(pool.submit(() -> {
                        registry.record(identity);
                        registry.contains(identity);
                        if (registry.size() > 5) {
                            violated.set(true);
                        }
                    }));
                }
                for (Future<?> future : futures) {
                    future.get();
                }
            } finally {
                pool.shutdownNow();
            }

            assertThat(violated.get()).as("rodada %d", round).isFalse();
            assertThat(registry.size()).isEqualTo(5);
        }
    }
}
