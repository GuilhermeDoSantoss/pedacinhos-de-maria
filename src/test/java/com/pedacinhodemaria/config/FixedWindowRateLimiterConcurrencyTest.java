package com.pedacinhodemaria.config;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * S38 P4.2 — invariantes do limitador sob concorrência. Complementa FixedWindowRateLimiterAdmissionTest
 * (que não foi alterado) com cenários que o cobrem de outros ângulos: expiração concorrente, vazamento
 * de vagas, geração nova da mesma chave e overflow limitado. Nenhum Thread.sleep: o tempo vem de um
 * relógio manual seguro para uso concorrente.
 */
class FixedWindowRateLimiterConcurrencyTest {

    private static final int CAPACITY = 8;

    /** Relógio manual seguro entre threads. */
    private static final class AtomicClock extends Clock {
        private final AtomicLong millis = new AtomicLong(1_000_000L);

        void advance(Duration d) {
            millis.addAndGet(d.toMillis());
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(millis.get());
        }

        @Override
        public long millis() {
            return millis.get();
        }
    }

    private static void runAll(int threads, List<Runnable> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (Runnable task : tasks) {
                futures.add(pool.submit(task));
            }
            for (Future<?> future : futures) {
                future.get();
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void capacidadeNuncaEExcedidaComExpiracaoAdmissaoELiberacaoConcorrentes() throws Exception {
        for (int round = 0; round < 20; round++) {
            AtomicClock clock = new AtomicClock();
            FixedWindowRateLimiter limiter =
                    new FixedWindowRateLimiter(1, Duration.ofSeconds(10), CAPACITY, clock);
            AtomicBoolean violated = new AtomicBoolean();
            AtomicInteger worstSeen = new AtomicInteger();
            List<Runnable> tasks = new ArrayList<>();
            for (int i = 0; i < 10_000; i++) {
                int n = i;
                tasks.add(() -> {
                    String key = "k" + (n % 40);
                    switch (n % 5) {
                        case 0 -> limiter.release(key);
                        case 1 -> clock.advance(Duration.ofSeconds(3));
                        default -> limiter.tryAcquire(key);
                    }
                    int seen = limiter.trackedKeys();
                    if (seen > CAPACITY) {
                        violated.set(true);
                        worstSeen.accumulateAndGet(seen, Math::max);
                    }
                });
            }
            runAll(64, tasks);

            assertThat(violated.get()).as("rodada %d, maior valor observado %d", round, worstSeen.get()).isFalse();
            assertThat(limiter.trackedKeys()).isLessThanOrEqualTo(CAPACITY);
        }
    }

    @Test
    void depoisDeUmaTempestadeNenhumaVagaFicaPresaNemSobra() throws Exception {
        for (int round = 0; round < 20; round++) {
            AtomicClock clock = new AtomicClock();
            FixedWindowRateLimiter limiter =
                    new FixedWindowRateLimiter(1, Duration.ofMinutes(1), CAPACITY, clock);
            List<Runnable> tasks = new ArrayList<>();
            for (int i = 0; i < 10_000; i++) {
                int n = i;
                tasks.add(() -> {
                    String key = "k" + (n % 50);
                    if (n % 3 == 0) {
                        limiter.release(key);
                    } else {
                        limiter.tryAcquire(key);
                    }
                });
            }
            runAll(64, tasks);

            // Esvaziar: toda vaga que o limitador acredita ocupar precisa ser liberável por uma chave existente.
            for (int k = 0; k < 50; k++) {
                limiter.release("k" + k);
            }
            assertThat(limiter.trackedKeys()).as("rodada %d: mapa vazio", round).isZero();

            // E a capacidade inteira precisa estar disponível de novo: nenhuma vaga vazou.
            long untrackedBefore = limiter.untrackedRequests();
            for (int k = 0; k < CAPACITY; k++) {
                assertThat(limiter.tryAcquire("novo-" + k).allowed()).isTrue();
            }
            assertThat(limiter.trackedKeys()).as("rodada %d", round).isEqualTo(CAPACITY);
            assertThat(limiter.untrackedRequests()).as("rodada %d: nenhuma chave caiu no overflow", round)
                    .isEqualTo(untrackedBefore);

            // E nenhuma vaga a mais existe: a próxima chave nova vai para o overflow.
            limiter.tryAcquire("excedente");
            assertThat(limiter.trackedKeys()).isEqualTo(CAPACITY);
            assertThat(limiter.untrackedRequests()).isEqualTo(untrackedBefore + 1);
        }
    }

    @Test
    void passagemComMapaCheioEExatamenteORastreadoMaisOTetoDeOverflowSobConcorrencia() throws Exception {
        for (int round = 0; round < 20; round++) {
            AtomicClock clock = new AtomicClock();
            FixedWindowRateLimiter limiter =
                    new FixedWindowRateLimiter(1, Duration.ofMinutes(1), CAPACITY, 12, clock);
            AtomicInteger allowed = new AtomicInteger();
            CountDownLatch start = new CountDownLatch(1);
            List<Runnable> tasks = new ArrayList<>();
            for (int i = 0; i < 200; i++) {
                String key = "key-" + i;
                tasks.add(() -> {
                    try {
                        start.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    if (limiter.tryAcquire(key).allowed()) {
                        allowed.incrementAndGet();
                    }
                });
            }
            ExecutorService pool = Executors.newFixedThreadPool(64);
            List<Future<?>> futures = new ArrayList<>();
            try {
                tasks.forEach(task -> futures.add(pool.submit(task)));
                start.countDown();
                for (Future<?> future : futures) {
                    future.get();
                }
            } finally {
                pool.shutdownNow();
            }

            assertThat(limiter.trackedKeys()).isEqualTo(CAPACITY);
            assertThat(allowed.get()).as("rodada %d: 8 rastreadas + 12 de overflow", round).isEqualTo(20);
            assertThat(limiter.untrackedRequests()).isEqualTo(192);
            assertThat(limiter.overflowRejected()).isEqualTo(180);
        }
    }

    @Test
    void mesmaChaveConcorrenteAceitaExatamenteOLimiteEmCadaGeracaoDeJanela() throws Exception {
        AtomicClock clock = new AtomicClock();
        FixedWindowRateLimiter limiter = new FixedWindowRateLimiter(5, Duration.ofSeconds(60), CAPACITY, clock);
        for (int generation = 0; generation < 5; generation++) {
            AtomicInteger allowed = new AtomicInteger();
            List<Runnable> tasks = new ArrayList<>();
            for (int i = 0; i < 300; i++) {
                tasks.add(() -> {
                    if (limiter.tryAcquire("hot").allowed()) {
                        allowed.incrementAndGet();
                    }
                });
            }
            runAll(32, tasks);

            assertThat(allowed.get()).as("geração %d", generation).isEqualTo(5);
            assertThat(limiter.trackedKeys()).isEqualTo(1);
            clock.advance(Duration.ofSeconds(60));
        }
    }

    @Test
    void janelaVencidaSubstituidaNaMesmaChaveNaoOcupaNemLiberaUmaSegundaVaga() {
        AtomicClock clock = new AtomicClock();
        FixedWindowRateLimiter limiter = new FixedWindowRateLimiter(1, Duration.ofSeconds(60), 2, clock);
        limiter.tryAcquire("a");
        limiter.tryAcquire("b");

        clock.advance(Duration.ofSeconds(60));
        assertThat(limiter.tryAcquire("a").allowed()).as("nova geração de a").isTrue();
        assertThat(limiter.trackedKeys()).isEqualTo(2);

        // Chave nova com o mapa "cheio": a limpeza remove só b (vencida), nunca a geração nova de a.
        assertThat(limiter.tryAcquire("c").allowed()).isTrue();
        assertThat(limiter.trackedKeys()).isEqualTo(2);
        assertThat(limiter.untrackedRequests()).isZero();
        assertThat(limiter.tryAcquire("a").allowed()).as("a continua rastreada e limitada").isFalse();
        assertThat(limiter.tryAcquire("c").allowed()).as("c foi rastreada de verdade").isFalse();
    }

    @Test
    void liberarDuasVezesAMesmaChaveLiberaUmaUnicaVaga() {
        AtomicClock clock = new AtomicClock();
        FixedWindowRateLimiter limiter = new FixedWindowRateLimiter(1, Duration.ofMinutes(1), 2, clock);
        limiter.tryAcquire("a");
        limiter.tryAcquire("b");

        limiter.release("a");
        limiter.release("a");

        assertThat(limiter.trackedKeys()).isEqualTo(1);
        assertThat(limiter.tryAcquire("c").allowed()).isTrue();
        assertThat(limiter.tryAcquire("d").allowed()).as("d vai para o overflow: só havia uma vaga livre").isTrue();
        assertThat(limiter.trackedKeys()).isEqualTo(2);
        assertThat(limiter.untrackedRequests()).isEqualTo(1);
    }

    @Test
    void retryAfterContinuaCorretoNoOverflowEDepoisDaLimpeza() {
        AtomicClock clock = new AtomicClock();
        FixedWindowRateLimiter limiter = new FixedWindowRateLimiter(1, Duration.ofSeconds(60), 1, 1, clock);
        limiter.tryAcquire("a");
        assertThat(limiter.tryAcquire("x").allowed()).as("único passe do overflow").isTrue();

        clock.advance(Duration.ofSeconds(20));
        FixedWindowRateLimiter.Decision rejected = limiter.tryAcquire("y");

        assertThat(rejected.allowed()).isFalse();
        assertThat(rejected.retryAfterSeconds()).isEqualTo(40);
    }
}
