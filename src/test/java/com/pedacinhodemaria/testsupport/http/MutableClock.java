package com.pedacinhodemaria.testsupport.http;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

/** Relógio controlado pelo teste: elimina Thread.sleep e torna janelas de tempo determinísticas. */
public final class MutableClock extends Clock {

    private volatile long millis = 1_700_000_000_000L;

    public void advance(Duration duration) {
        millis += duration.toMillis();
    }

    public void rewind(Duration duration) {
        millis -= duration.toMillis();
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
        return Instant.ofEpochMilli(millis);
    }

    @Override
    public long millis() {
        return millis;
    }
}
