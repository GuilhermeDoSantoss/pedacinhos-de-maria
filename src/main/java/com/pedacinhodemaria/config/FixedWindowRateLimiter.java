package com.pedacinhodemaria.config;

import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Limitador de janela fixa, em memória, por chave. Sem dependências externas.
 *
 * Todo o estado mutável (mapa de janelas, balde de overflow, contadores e instante da última
 * limpeza) é protegido por UM único lock, com seções críticas curtas e sem I/O. O volume esperado
 * (um restaurante) torna esse custo irrelevante e, em troca, cada operação é atômica em relação às
 * demais e trackedKeys() é uma leitura exata, não uma estimativa.
 *
 * Garantias:
 * - Contagem: com N chamadas simultâneas à mesma chave, exatamente maxRequests são aceitas por janela.
 * - Capacidade ESTRITA: o mapa jamais tem mais de maxTrackedKeys chaves em nenhum instante observável
 *   por tryAcquire, release ou trackedKeys, qualquer que seja a concorrência.
 * - Sem passagem ilimitada: com o mapa cheio, chaves novas NÃO passam livres nem são bloqueadas por
 *   inteiro. Compartilham um único balde de overflow com teto próprio (overflowMaxRequests por janela,
 *   no total). A passagem de chaves não rastreadas fica limitada a esse teto e é medida
 *   (untrackedRequests, overflowRejected).
 * - Liberação única: release remove a janela ATUAL da chave, se existir; chave ausente é ignorada.
 *   Não há contador de vagas separado do mapa, então não existe vaga que possa ser liberada duas vezes
 *   nem vaga de uma geração antiga que atinja uma janela nova da mesma chave.
 * - Limpeza de janelas vencidas: só quando o mapa enche e uma chave nova chega, no máximo uma vez por
 *   intervalo (a varredura é O(n); sem esse intervalo um flood de chaves novas viraria amplificação de CPU).
 * - Tempo vem de um Clock injetado (testes determinísticos, sem sleep).
 *
 * Trade-off assumido (não existe solução perfeita sem identidade confiável ou armazenamento
 * compartilhado): se um atacante encher o mapa com chaves vivas, chaves NOVAS passam a disputar o
 * balde de overflow e podem receber 429 até o fim da janela. Chaves já rastreadas continuam com o
 * limite individual. Quem chama pode reduzir esse risco liberando chaves inúteis (release).
 *
 * Limitações (documentadas, não escondidas):
 * - Por instância: com mais de uma instância do backend, o limite efetivo é N × maxRequests.
 * - Reinício da aplicação zera todos os contadores.
 * - Janela fixa permite até 2 × maxRequests em torno da virada de janela.
 */
public final class FixedWindowRateLimiter {

    /** Teto do balde de overflow, por padrão, em múltiplos de maxRequests. */
    public static final int DEFAULT_OVERFLOW_MULTIPLIER = 10;

    /** Resultado de uma tentativa. retryAfterSeconds só é significativo quando allowed = false. */
    public record Decision(boolean allowed, long retryAfterSeconds) {
        static final Decision ALLOWED = new Decision(true, 0);
    }

    private static final class Window {
        final long startMillis;
        int count;

        Window(long startMillis) {
            this.startMillis = startMillis;
        }
    }

    private static final long NEVER = Long.MIN_VALUE;

    private final int maxRequests;
    private final long windowMillis;
    private final int maxTrackedKeys;
    private final int overflowMaxRequests;
    private final long purgeIntervalMillis;
    private final Clock clock;

    private final Object lock = new Object();

    // Tudo abaixo só é lido ou escrito com "lock" tomado.
    private final Map<String, Window> windows = new HashMap<>();
    private long lastPurgeMillis = NEVER;
    private Window overflowWindow;
    private long untrackedRequests;
    private long overflowRejected;

    public FixedWindowRateLimiter(int maxRequests, Duration window, int maxTrackedKeys, Clock clock) {
        this(maxRequests, window, maxTrackedKeys,
                (int) Math.min(Integer.MAX_VALUE, (long) maxRequests * DEFAULT_OVERFLOW_MULTIPLIER), clock);
    }

    public FixedWindowRateLimiter(int maxRequests, Duration window, int maxTrackedKeys,
                                  int overflowMaxRequests, Clock clock) {
        if (maxRequests <= 0) {
            throw new IllegalArgumentException("maxRequests deve ser positivo");
        }
        if (window == null || window.toMillis() <= 0) {
            throw new IllegalArgumentException("window deve ser positiva");
        }
        if (maxTrackedKeys <= 0) {
            throw new IllegalArgumentException("maxTrackedKeys deve ser positivo");
        }
        if (overflowMaxRequests <= 0) {
            throw new IllegalArgumentException("overflowMaxRequests deve ser positivo");
        }
        this.maxRequests = maxRequests;
        this.windowMillis = window.toMillis();
        this.maxTrackedKeys = maxTrackedKeys;
        this.overflowMaxRequests = overflowMaxRequests;
        this.purgeIntervalMillis = Math.max(1, Math.min(1_000, windowMillis / 4));
        this.clock = clock;
    }

    public Decision tryAcquire(String key) {
        long now = clock.millis();
        synchronized (lock) {
            Window window = windows.get(key);
            if (window == null) {
                if (windows.size() >= maxTrackedKeys) {
                    // Mapa cheio e a chave é nova: libera janelas vencidas (no máximo 1x por intervalo)
                    // e tenta de novo antes de recorrer ao balde de overflow.
                    purgeExpiredIfDue(now);
                }
                if (windows.size() >= maxTrackedKeys) {
                    return tryOverflow(now);
                }
                window = new Window(now);
                windows.put(key, window);
            } else if (now - window.startMillis >= windowMillis) {
                window = new Window(now);
                windows.put(key, window); // substitui a janela vencida; o tamanho do mapa não muda
            }
            if (window.count < maxRequests) {
                window.count++;
                return Decision.ALLOWED;
            }
            return new Decision(false, retryAfterSeconds(window, now));
        }
    }

    /** Chamar somente com o lock tomado. */
    private Decision tryOverflow(long now) {
        if (overflowWindow == null || now - overflowWindow.startMillis >= windowMillis) {
            overflowWindow = new Window(now);
        }
        untrackedRequests++;
        if (overflowWindow.count < overflowMaxRequests) {
            overflowWindow.count++;
            return Decision.ALLOWED;
        }
        overflowRejected++;
        return new Decision(false, retryAfterSeconds(overflowWindow, now));
    }

    /** Chamar somente com o lock tomado. */
    private void purgeExpiredIfDue(long now) {
        if (lastPurgeMillis != NEVER && now >= lastPurgeMillis && now - lastPurgeMillis < purgeIntervalMillis) {
            return;
        }
        lastPurgeMillis = now;
        Iterator<Window> it = windows.values().iterator();
        while (it.hasNext()) {
            if (now - it.next().startMillis >= windowMillis) {
                it.remove();
            }
        }
    }

    /**
     * Esquece a chave e libera sua vaga. Serve para quem sabe, depois de atender a requisição, que a
     * chave não merece ficar rastreada (por exemplo um código de pedido inexistente), evitando que
     * chaves inúteis ocupem a capacidade. Chave ausente: nada acontece.
     */
    public void release(String key) {
        synchronized (lock) {
            windows.remove(key);
        }
    }

    /**
     * Devolve UMA requisição já contada da chave, sem apagar as demais. Quando a contagem zera, a chave deixa de
     * ser rastreada e libera a vaga. Diferente de {@link #release}: quem compartilha a chave com outras
     * requisições legítimas (por exemplo grafias diferentes do mesmo código de pedido) não consegue zerar o
     * contador delas. Chave ausente ou atendida pelo balde de overflow: nada acontece.
     */
    public void refund(String key) {
        synchronized (lock) {
            Window window = windows.get(key);
            if (window == null) {
                return;
            }
            if (window.count > 0) {
                window.count--;
            }
            if (window.count == 0) {
                windows.remove(key);
            }
        }
    }

    private long retryAfterSeconds(Window window, long now) {
        long remainingMillis = Math.min(windowMillis, window.startMillis + windowMillis - now);
        return Math.max(1, (remainingMillis + 999) / 1000);
    }

    /** Quantidade de chaves rastreadas agora (leitura exata); nunca excede maxTrackedKeys. */
    public int trackedKeys() {
        synchronized (lock) {
            return windows.size();
        }
    }

    /** Requisições tratadas pelo balde de overflow (aceitas ou rejeitadas) por falta de vaga no mapa. */
    public long untrackedRequests() {
        synchronized (lock) {
            return untrackedRequests;
        }
    }

    /** Requisições rejeitadas pelo balde de overflow (esgotou o teto compartilhado). */
    public long overflowRejected() {
        synchronized (lock) {
            return overflowRejected;
        }
    }
}
