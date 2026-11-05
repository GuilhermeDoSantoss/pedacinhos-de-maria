package com.pedacinhodemaria.config;

import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Conjunto pequeno, em memória, de identidades (e-mails) que autenticaram COM SUCESSO há pouco
 * tempo. Só entra quem apresentou a senha correta (resposta 200 do login), então um atacante que
 * apenas varre e-mails não consegue poluí-lo. Capacidade estrita e expiração por TTL, ambas medidas
 * pelo Clock injetado.
 *
 * Todo o estado é protegido por um único lock (seções críticas curtas, sem I/O); size() é exato.
 *
 * Perdido a cada reinício da aplicação: depois dele, ninguém está na lista até autenticar de novo.
 */
public final class RecentSuccessRegistry {

    private final Clock clock;
    private final long ttlMillis;
    private final int maxEntries;
    private final Object lock = new Object();
    private final Map<String, Long> expiresAtMillis = new HashMap<>();

    public RecentSuccessRegistry(Clock clock, Duration ttl, int maxEntries) {
        if (ttl == null || ttl.toMillis() <= 0) {
            throw new IllegalArgumentException("ttl deve ser positivo");
        }
        if (maxEntries <= 0) {
            throw new IllegalArgumentException("maxEntries deve ser positivo");
        }
        this.clock = clock;
        this.ttlMillis = ttl.toMillis();
        this.maxEntries = maxEntries;
    }

    public boolean contains(String identity) {
        long now = clock.millis();
        synchronized (lock) {
            Long expires = expiresAtMillis.get(identity);
            return expires != null && expires > now;
        }
    }

    /** Registra (ou renova) a identidade. Com o conjunto cheio de entradas vivas, a nova é ignorada. */
    public void record(String identity) {
        long now = clock.millis();
        long expires = now + ttlMillis;
        synchronized (lock) {
            if (!expiresAtMillis.containsKey(identity) && expiresAtMillis.size() >= maxEntries) {
                purgeExpired(now);
                if (expiresAtMillis.size() >= maxEntries) {
                    return;
                }
            }
            expiresAtMillis.put(identity, expires);
        }
    }

    public int size() {
        synchronized (lock) {
            return expiresAtMillis.size();
        }
    }

    /** Chamar somente com o lock tomado. */
    private void purgeExpired(long now) {
        Iterator<Long> it = expiresAtMillis.values().iterator();
        while (it.hasNext()) {
            if (it.next() <= now) {
                it.remove();
            }
        }
    }
}
