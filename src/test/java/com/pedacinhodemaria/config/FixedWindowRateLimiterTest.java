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
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** S38 P4 — núcleo do limitador. Tempo por Clock injetado: nenhum Thread.sleep. */
class FixedWindowRateLimiterTest {

    private final MutableClock clock = new MutableClock();

    @Test
    void aceitaAteOLimiteERejeitaAPartirDele() {
        FixedWindowRateLimiter limiter = new FixedWindowRateLimiter(3, Duration.ofSeconds(60), 100, clock);

        assertThat(limiter.tryAcquire("k").allowed()).isTrue();
        assertThat(limiter.tryAcquire("k").allowed()).isTrue();
        assertThat(limiter.tryAcquire("k").allowed()).isTrue();
        FixedWindowRateLimiter.Decision rejected = limiter.tryAcquire("k");

        assertThat(rejected.allowed()).isFalse();
        assertThat(rejected.retryAfterSeconds()).isEqualTo(60);
    }

    @Test
    void retryAfterDiminuiComOTempoEArredondaParaCima() {
        FixedWindowRateLimiter limiter = new FixedWindowRateLimiter(1, Duration.ofSeconds(60), 100, clock);
        limiter.tryAcquire("k");

        clock.advance(Duration.ofSeconds(20));
        assertThat(limiter.tryAcquire("k").retryAfterSeconds()).isEqualTo(40);

        clock.advance(Duration.ofMillis(39_999));
        FixedWindowRateLimiter.Decision lastMillis = limiter.tryAcquire("k");
        assertThat(lastMillis.allowed()).isFalse();
        assertThat(lastMillis.retryAfterSeconds()).isEqualTo(1);
    }

    @Test
    void voltaAAceitarQuandoAJanelaExpira() {
        FixedWindowRateLimiter limiter = new FixedWindowRateLimiter(1, Duration.ofSeconds(60), 100, clock);
        limiter.tryAcquire("k");
        assertThat(limiter.tryAcquire("k").allowed()).isFalse();

        clock.advance(Duration.ofSeconds(60));

        assertThat(limiter.tryAcquire("k").allowed()).isTrue();
    }

    @Test
    void chavesDistintasTemContadoresIndependentes() {
        FixedWindowRateLimiter limiter = new FixedWindowRateLimiter(1, Duration.ofMinutes(1), 100, clock);

        assertThat(limiter.tryAcquire("A").allowed()).isTrue();
        assertThat(limiter.tryAcquire("A").allowed()).isFalse();
        assertThat(limiter.tryAcquire("B").allowed()).isTrue();
    }

    @Test
    void memoriaLimitadaChaveNovaComMapaCheioPassaSemContagemENuncaExcedeOTeto() {
        FixedWindowRateLimiter limiter = new FixedWindowRateLimiter(1, Duration.ofMinutes(1), 5, clock);
        for (int i = 0; i < 5; i++) {
            limiter.tryAcquire("k" + i);
        }
        assertThat(limiter.trackedKeys()).isEqualTo(5);

        assertThat(limiter.tryAcquire("nova").allowed()).isTrue();
        assertThat(limiter.tryAcquire("nova").allowed()).isTrue();

        assertThat(limiter.trackedKeys()).isLessThanOrEqualTo(5);
        assertThat(limiter.untrackedRequests()).isEqualTo(2);
        assertThat(limiter.tryAcquire("k0").allowed()).isFalse(); // chave já rastreada continua limitada
    }

    @Test
    void janelasVencidasLiberamEspacoQuandoOTetoEAtingido() {
        FixedWindowRateLimiter limiter = new FixedWindowRateLimiter(1, Duration.ofMinutes(1), 3, clock);
        limiter.tryAcquire("a");
        limiter.tryAcquire("b");
        limiter.tryAcquire("c");

        clock.advance(Duration.ofMinutes(1));

        assertThat(limiter.tryAcquire("d").allowed()).isTrue();
        assertThat(limiter.tryAcquire("d").allowed()).isFalse(); // d foi rastreada de verdade
        assertThat(limiter.trackedKeys()).isLessThanOrEqualTo(3);
    }

    @Test
    void sobConcorrenciaExatamenteOLimiteEAceito() throws Exception {
        FixedWindowRateLimiter limiter = new FixedWindowRateLimiter(10, Duration.ofMinutes(1), 100, clock);
        ExecutorService pool = Executors.newFixedThreadPool(32);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger accepted = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < 500; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    if (limiter.tryAcquire("hot").allowed()) {
                        accepted.incrementAndGet();
                    }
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

        assertThat(accepted.get()).isEqualTo(10);
    }

    @Test
    void relogioQueVoltaNaoQuebraNemDevolveRetryAfterAbsurdo() {
        FixedWindowRateLimiter limiter = new FixedWindowRateLimiter(1, Duration.ofMinutes(1), 10, clock);
        limiter.tryAcquire("x");

        clock.rewind(Duration.ofSeconds(500));
        FixedWindowRateLimiter.Decision decision = limiter.tryAcquire("x");

        assertThat(decision.allowed()).isFalse();
        assertThat(decision.retryAfterSeconds()).isBetween(1L, 60L);
    }

    @Test
    void argumentosInvalidosSaoRecusadosNaConstrucao() {
        assertThatThrownBy(() -> new FixedWindowRateLimiter(0, Duration.ofSeconds(1), 1, clock))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new FixedWindowRateLimiter(1, Duration.ZERO, 1, clock))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new FixedWindowRateLimiter(1, Duration.ofSeconds(1), 0, clock))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void chaveReservadaGanhaJanelaPropriaComOMapaCheioEOOverflowEsgotado() {
        FixedWindowRateLimiter limiter = new FixedWindowRateLimiter(2, Duration.ofSeconds(60), 3, 4, 1, clock);
        for (int i = 0; i < 3; i++) {
            limiter.tryAcquire("spray" + i);                        // enche o mapa geral
        }
        for (int i = 0; i < 4; i++) {
            limiter.tryAcquire("overflow" + i);                     // esgota o balde de overflow
        }

        assertThat(limiter.tryAcquire("comum").allowed()).as("chave comum cai no overflow esgotado").isFalse();
        assertThat(limiter.tryAcquire("conhecida", true).allowed()).isTrue();
        assertThat(limiter.tryAcquire("conhecida", true).allowed()).isTrue();
        assertThat(limiter.tryAcquire("conhecida", true).allowed()).as("continua sujeita ao próprio limite").isFalse();
        assertThat(limiter.trackedKeys()).isEqualTo(4);
    }

    @Test
    void vagasReservadasSaoLimitadas() {
        FixedWindowRateLimiter limiter = new FixedWindowRateLimiter(2, Duration.ofSeconds(60), 1, 1, 1, clock);
        limiter.tryAcquire("spray");
        limiter.tryAcquire("overflow");

        assertThat(limiter.tryAcquire("conhecida-1", true).allowed()).isTrue();
        assertThat(limiter.tryAcquire("conhecida-2", true).allowed()).as("sem vaga reservada livre: overflow esgotado").isFalse();
        assertThat(limiter.trackedKeys()).isEqualTo(2);
    }

    @Test
    void marcarAChaveComoReservadaNaoZeraNemDuplicaAJanela() {
        FixedWindowRateLimiter limiter = new FixedWindowRateLimiter(2, Duration.ofSeconds(60), 10, 20, 5, clock);

        assertThat(limiter.tryAcquire("k").allowed()).isTrue();
        assertThat(limiter.tryAcquire("k", true).allowed()).isTrue();
        assertThat(limiter.tryAcquire("k", true).allowed()).isFalse();
        assertThat(limiter.tryAcquire("k").allowed()).isFalse();
    }

    @Test
    void recusaVagasReservadasNegativas() {
        assertThatThrownBy(() -> new FixedWindowRateLimiter(1, Duration.ofSeconds(1), 1, 1, -1, clock))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
