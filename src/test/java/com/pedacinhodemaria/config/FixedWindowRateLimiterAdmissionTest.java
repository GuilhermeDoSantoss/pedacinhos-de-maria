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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * S38 P4.1 — admissão de chaves novas e política de capacidade esgotada do limitador. Complementa
 * FixedWindowRateLimiterTest (que cobre a contagem por chave) sem alterá-lo.
 *
 * Os testes de concorrência afirmam INVARIANTES e contagens exatas que não dependem do
 * escalonamento das threads: a capacidade nunca é excedida e, com N chaves distintas e capacidade C,
 * exatamente C são rastreadas e o restante passa pelo balde de overflow.
 */
class FixedWindowRateLimiterAdmissionTest {

    private final MutableClock clock = new MutableClock();

    @Test
    void capacidadeEEstritaSobChavesDistintasConcorrentes() throws Exception {
        for (int round = 0; round < 200; round++) {
            FixedWindowRateLimiter limiter = new FixedWindowRateLimiter(1, Duration.ofSeconds(60), 5, 10, clock);
            ExecutorService pool = Executors.newFixedThreadPool(64);
            CountDownLatch start = new CountDownLatch(1);
            AtomicInteger allowed = new AtomicInteger();
            List<Future<?>> futures = new ArrayList<>();
            try {
                for (int i = 0; i < 64; i++) {
                    String key = "key-" + i;
                    futures.add(pool.submit(() -> {
                        start.await();
                        if (limiter.tryAcquire(key).allowed()) {
                            allowed.incrementAndGet();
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

            assertThat(limiter.trackedKeys()).as("rodada %d", round).isEqualTo(5);
            // 5 chaves rastreadas (1 aceita cada) + 10 do balde de overflow = 15; as outras 49 são rejeitadas
            assertThat(allowed.get()).as("rodada %d", round).isEqualTo(15);
            assertThat(limiter.untrackedRequests()).as("rodada %d", round).isEqualTo(59);
            assertThat(limiter.overflowRejected()).as("rodada %d", round).isEqualTo(49);
        }
    }

    @Test
    void comOMapaCheioChavesNovasNaoPassamSemLimite() {
        FixedWindowRateLimiter limiter = new FixedWindowRateLimiter(1, Duration.ofSeconds(60), 1, clock);
        limiter.tryAcquire("order-A");

        int allowed = 0;
        for (int i = 0; i < 1000; i++) {
            if (limiter.tryAcquire("order-B").allowed()) {
                allowed++;
            }
        }

        assertThat(allowed).as("teto de overflow = 10 x maxRequests").isEqualTo(10);
        assertThat(limiter.untrackedRequests()).isEqualTo(1000);
        assertThat(limiter.overflowRejected()).isEqualTo(990);
    }

    @Test
    void oTetoDeOverflowPadraoEDezVezesOLimiteIndividual() {
        FixedWindowRateLimiter limiter = new FixedWindowRateLimiter(6, Duration.ofMinutes(1), 1, clock);
        limiter.tryAcquire("tracked");

        long allowed = java.util.stream.IntStream.range(0, 200)
                .filter(i -> limiter.tryAcquire("new-" + i).allowed())
                .count();

        assertThat(allowed).isEqualTo(60);
    }

    @Test
    void oTetoDeOverflowPodeSerConfiguradoSeparadamente() {
        FixedWindowRateLimiter limiter = new FixedWindowRateLimiter(6, Duration.ofMinutes(1), 1, 3, clock);
        limiter.tryAcquire("tracked");

        long allowed = java.util.stream.IntStream.range(0, 50)
                .filter(i -> limiter.tryAcquire("new-" + i).allowed())
                .count();

        assertThat(allowed).isEqualTo(3);
    }

    @Test
    void chaveJaRastreadaContinuaComSeuLimiteIndividualDuranteOFlood() {
        FixedWindowRateLimiter limiter = new FixedWindowRateLimiter(2, Duration.ofSeconds(60), 3, clock);
        limiter.tryAcquire("pedido-legitimo");
        limiter.tryAcquire("x");
        limiter.tryAcquire("y");

        for (int i = 0; i < 500; i++) {
            limiter.tryAcquire("lixo-" + i);
        }

        assertThat(limiter.tryAcquire("pedido-legitimo").allowed()).isTrue();
        assertThat(limiter.tryAcquire("pedido-legitimo").allowed()).isFalse();
        assertThat(limiter.trackedKeys()).isEqualTo(3);
    }

    @Test
    void recuperaDepoisDaJanelaChavesNovasVoltamASerRastreadas() {
        FixedWindowRateLimiter limiter = new FixedWindowRateLimiter(1, Duration.ofSeconds(60), 2, clock);
        limiter.tryAcquire("a");
        limiter.tryAcquire("b");
        for (int i = 0; i < 50; i++) {
            limiter.tryAcquire("flood-" + i);
        }

        clock.advance(Duration.ofSeconds(60));

        assertThat(limiter.tryAcquire("nova").allowed()).isTrue();
        assertThat(limiter.tryAcquire("nova").allowed()).as("agora rastreada de verdade").isFalse();
        assertThat(limiter.trackedKeys()).isLessThanOrEqualTo(2);
    }

    @Test
    void releaseLiberaAVagaEAChaveSeguinteEntraRastreada() {
        FixedWindowRateLimiter limiter = new FixedWindowRateLimiter(1, Duration.ofMinutes(1), 2, clock);
        limiter.tryAcquire("a");
        limiter.tryAcquire("b");
        assertThat(limiter.trackedKeys()).isEqualTo(2);

        limiter.release("a");

        assertThat(limiter.trackedKeys()).isEqualTo(1);
        assertThat(limiter.tryAcquire("c").allowed()).isTrue();
        assertThat(limiter.tryAcquire("c").allowed()).as("c foi rastreada").isFalse();
        assertThat(limiter.untrackedRequests()).isZero();
    }

    @Test
    void releaseDeChaveInexistenteEInofensivo() {
        FixedWindowRateLimiter limiter = new FixedWindowRateLimiter(1, Duration.ofMinutes(1), 2, clock);
        limiter.tryAcquire("a");

        limiter.release("nunca-vista");
        limiter.release("nunca-vista");

        assertThat(limiter.trackedKeys()).isEqualTo(1);
        assertThat(limiter.tryAcquire("b").allowed()).isTrue();
        assertThat(limiter.tryAcquire("c").allowed()).as("sem vaga fantasma: c vai para overflow").isTrue();
        assertThat(limiter.untrackedRequests()).isEqualTo(1);
    }

    @Test
    void capacidadeNuncaEExcedidaSobAdmissaoELiberacaoConcorrentes() throws Exception {
        FixedWindowRateLimiter limiter = new FixedWindowRateLimiter(1, Duration.ofMinutes(1), 8, clock);
        ExecutorService pool = Executors.newFixedThreadPool(64);
        AtomicBoolean violated = new AtomicBoolean();
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < 20_000; i++) {
                int n = i;
                futures.add(pool.submit(() -> {
                    String key = "k" + (n % 50);
                    if (n % 3 == 0) {
                        limiter.release(key);
                    } else {
                        limiter.tryAcquire(key);
                    }
                    if (limiter.trackedKeys() > 8) {
                        violated.set(true);
                    }
                    return null;
                }));
            }
            for (Future<?> future : futures) {
                future.get();
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(violated.get()).isFalse();
        assertThat(limiter.trackedKeys()).isLessThanOrEqualTo(8);
    }

    @Test
    void limpezaQuandoCheioLiberaTodasAsVagasVencidasDeUmaVez() {
        FixedWindowRateLimiter limiter = new FixedWindowRateLimiter(1, Duration.ofMinutes(1), 3, clock);
        limiter.tryAcquire("a");
        limiter.tryAcquire("b");
        limiter.tryAcquire("c");

        clock.advance(Duration.ofMinutes(1));
        limiter.tryAcquire("d");

        assertThat(limiter.trackedKeys()).as("a, b e c expiraram; só d ficou").isEqualTo(1);
    }

    @Test
    void overflowInvalidoEhRecusadoNaConstrucao() {
        assertThatThrownBy(() -> new FixedWindowRateLimiter(1, Duration.ofMinutes(1), 1, 0, clock))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
