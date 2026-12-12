package com.pedacinhodemaria.testsupport.http;

import java.io.InputStream;
import java.util.Arrays;

/** Gera bytes sob demanda (finito ou infinito) sem alocar o corpo inteiro. */
public final class RepeatingStream extends InputStream {

    private final long total;
    private final boolean infinite;
    private long produced;

    private RepeatingStream(long total, boolean infinite) {
        this.total = total;
        this.infinite = infinite;
    }

    public static RepeatingStream ofSize(long bytes) {
        return new RepeatingStream(bytes, false);
    }

    public static RepeatingStream infinite() {
        return new RepeatingStream(0, true);
    }

    @Override
    public int read() {
        if (!infinite && produced >= total) {
            return -1;
        }
        produced++;
        return 'a';
    }

    @Override
    public int read(byte[] buffer, int offset, int length) {
        if (!infinite && produced >= total) {
            return -1;
        }
        int count = infinite ? length : (int) Math.min(length, total - produced);
        Arrays.fill(buffer, offset, offset + count, (byte) 'a');
        produced += count;
        return count;
    }
}
