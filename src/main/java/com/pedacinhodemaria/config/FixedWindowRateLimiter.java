package com.pedacinhodemaria.config;

import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Limitador de janela fixa, em memória, por chave. Sem dependências externas.
 *
 * Garantias:
 * - Concorrência: a decisão de cada chave é atômica (ConcurrentHashMap#compute); com N chamadas
 *   simultâneas à mesma chave, exatamente maxRequests são aceitas por janela.
 * - Memória limitada: no máximo maxTrackedKeys chaves. Ao atingir o teto, janelas vencidas são
 *   descartadas; se ainda estiver cheio, chaves NOVAS passam sem contagem (fail-open, contabilizado
 *   em untrackedRequests). Escolha deliberada: um flood de chaves aleatórias não pode derrubar
 *   usuários legítimos. Custo: esse flood também pode zerar a contagem de uma chave alvo.
 * - Tempo vem de um Clock injetado (testes determinísticos, sem sleep).
 *
 * Limitações (documentadas, não escondidas):
 * - Por instância: com mais de uma instância do backend, o limite efetivo é N × maxRequests.
 * - Reinício da aplicação zera todos os contadores.
 * - Janela fixa permite até 2 × maxRequests em torno da virada de janela.
 */
public final class FixedWindowRateLimiter {

    /** Resultado de uma tentativa. retryAfterSeconds só é significativo quando allowed = false. */
    public record Decision(boolean allowed, long retryAfterSeconds) {
        static final Decision ALLOWED = new Decision(true, 0);
    }

    private static final class Window {
        final long startMillis;
        int count; // só acessado dentro de ConcurrentHashMap#compute (travado por chave)

        Window(long startMillis) {
            this.startMillis = startMillis;
        }
    }

    private final int maxRequests;
    private final long windowMillis;
    private final int maxTrackedKeys;
    private final Clock clock;
    private final ConcurrentHashMap<String, Window> windows = new ConcurrentHashMap<>();
    private final AtomicLong untrackedRequests = new AtomicLong();

    public FixedWindowRateLimiter(int maxRequests, Duration window, int maxTrackedKeys, Clock clock) {
        if (maxRequests <= 0) {
            throw new IllegalArgumentException("maxRequests deve ser positivo");
        }
        if (window == null || window.toMillis() <= 0) {
            throw new IllegalArgumentException("window deve ser positiva");
        }
        if (maxTrackedKeys <= 0) {
            throw new IllegalArgumentException("maxTrackedKeys deve ser positivo");
        }
        this.maxRequests = maxRequests;
        this.windowMillis = window.toMillis();
        this.maxTrackedKeys = maxTrackedKeys;
        this.clock = clock;
    }

    public Decision tryAcquire(String key) {
        long now = clock.millis();

        if (!windows.containsKey(key) && windows.size() >= maxTrackedKeys) {
            purgeExpired(now);
            if (!windows.containsKey(key) && windows.size() >= maxTrackedKeys) {
                untrackedRequests.incrementAndGet();
                return Decision.ALLOWED;
            }
        }

        Decision[] decision = new Decision[1];
        windows.compute(key, (k, current) -> {
            Window window = current;
            if (window == null || now - window.startMillis >= windowMillis) {
                window = new Window(now);
            }
            if (window.count < maxRequests) {
                window.count++;
                decision[0] = Decision.ALLOWED;
            } else {
                long remainingMillis = Math.min(windowMillis, window.startMillis + windowMillis - now);
                decision[0] = new Decision(false, Math.max(1, (remainingMillis + 999) / 1000));
            }
            return window;
        });
        return decision[0];
    }

    private void purgeExpired(long now) {
        windows.entrySet().removeIf(entry -> now - entry.getValue().startMillis >= windowMillis);
    }

    /** Quantidade de chaves atualmente rastreadas (para testes e diagnóstico). */
    public int trackedKeys() {
        return windows.size();
    }

    /** Requisições deixadas passar sem contagem porque o teto de chaves estava cheio. */
    public long untrackedRequests() {
        return untrackedRequests.get();
    }
}
