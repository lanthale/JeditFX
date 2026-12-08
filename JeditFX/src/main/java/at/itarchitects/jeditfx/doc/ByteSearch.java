package at.itarchitects.jeditfx.doc;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;

/**
 * Finds bytes in a byte array eight bytes at a time ("SWAR", SIMD within a
 * register): plain Java, fast on every platform.
 */
final class ByteSearch {

    private static final VarHandle LONGS = MethodHandles.byteArrayViewVarHandle(long[].class,
            ByteOrder.LITTLE_ENDIAN);
    private static final long ONES = 0x0101010101010101L;
    private static final long HIGHS = 0x8080808080808080L;

    private ByteSearch() {
    }

    /** Index of the first byte x or y in b[from, to), or to if there is none. */
    static int nextOf(byte[] b, int from, int to, byte x, byte y) {
        final long px = (x & 0xFFL) * ONES;
        final long py = (y & 0xFFL) * ONES;
        int i = from;
        for (int end = to - 8; i <= end; i += 8) {
            long v = (long) LONGS.get(b, i);
            long t = zeroBytes(v ^ px) | zeroBytes(v ^ py);
            if (t != 0) {
                // the lowest marked byte is exact (little endian: first in memory)
                return i + (Long.numberOfTrailingZeros(t) >>> 3);
            }
        }
        for (; i < to; i++) {
            if (b[i] == x || b[i] == y) {
                return i;
            }
        }
        return to;
    }

    /** High bit set in the lowest zero byte of v (and maybe in higher ones). */
    private static long zeroBytes(long v) {
        return (v - ONES) & ~v & HIGHS;
    }
}
