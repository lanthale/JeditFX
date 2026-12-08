package at.itarchitects.jeditfx.doc;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** The byte fast path must find exactly the same line ends as the unit loop. */
class LineScannerTest {

    private static List<Long> scan(DocumentEncoding enc, byte[] data, boolean fast, Random split, int stopAfter) {
        boolean old = LineScanner.fastPath;
        LineScanner.fastPath = fast;
        try {
            List<Long> ends = new ArrayList<>();
            LineScanner sc = new LineScanner(enc);
            LineScanner.Sink sink = (contentEnd, nextStart, virtual) -> {
                ends.add(contentEnd);
                ends.add(virtual ? -nextStart - 1 : nextStart);
                return ends.size() / 2 < stopAfter;
            };
            int pos = 0;
            while (pos < data.length && !sc.isStopped()) {
                int n = Math.min(data.length - pos, 1 + split.nextInt(70_000));
                // feed the chunk as a part of a larger buffer, like the readers do
                byte[] buf = new byte[n + 16];
                System.arraycopy(data, pos, buf, 8, n);
                sc.feed(buf, 8, 8 + n, pos - 8L, sink);
                pos += n;
            }
            if (!sc.isStopped()) {
                sc.finish(data.length, sink);
            }
            return ends;
        } finally {
            LineScanner.fastPath = old;
        }
    }

    private static byte[] randomText(Random rnd, Charset cs, int size) {
        String[] parts = {"a", "Hello world ", "äöü€", "日本語", "\n", "\r", "\r\n", "\t", "x"};
        StringBuilder sb = new StringBuilder();
        while (sb.length() < size) {
            if (rnd.nextInt(40) == 0) {
                // a long line, longer than a segment
                int len = LineScanner.SEGMENT_CHARS + rnd.nextInt(3 * LineScanner.SEGMENT_CHARS);
                for (int i = 0; i < len; i++) {
                    sb.append(rnd.nextInt(5) == 0 ? "é" : "z");
                }
            } else {
                sb.append(parts[rnd.nextInt(parts.length)]);
            }
        }
        return sb.toString().getBytes(cs);
    }

    @Test
    void fastPathEqualsUnitLoop() {
        Charset[] charsets = {StandardCharsets.UTF_8, StandardCharsets.ISO_8859_1, Charset.forName("Shift_JIS"),
            Charset.forName("ISO-2022-JP")};
        Random rnd = new Random(7);
        for (Charset cs : charsets) {
            DocumentEncoding enc = new DocumentEncoding(cs, 0);
            for (int round = 0; round < 5; round++) {
                byte[] data = randomText(rnd, cs, 300_000);
                long seed = rnd.nextLong();
                List<Long> slow = scan(enc, data, false, new Random(seed), Integer.MAX_VALUE);
                List<Long> fast = scan(enc, data, true, new Random(seed), Integer.MAX_VALUE);
                assertEquals(slow, fast, cs + " round " + round);
                // stopping in the middle gives the same state
                assertEquals(scan(enc, data, false, new Random(seed), 37),
                        scan(enc, data, true, new Random(seed), 37), cs + " stop");
            }
        }
    }

    @Test
    void searchFindsFirstOfTwoBytes() {
        Random rnd = new Random(3);
        for (int round = 0; round < 2000; round++) {
            byte[] b = new byte[rnd.nextInt(40)];
            for (int i = 0; i < b.length; i++) {
                b[i] = (byte) rnd.nextInt(256);
                if (b[i] == 10 || b[i] == 13) {
                    b[i] = 0;
                }
            }
            int at = b.length == 0 ? -1 : rnd.nextInt(b.length);
            if (at >= 0 && rnd.nextBoolean()) {
                b[at] = rnd.nextBoolean() ? (byte) 10 : (byte) 13;
            }
            int from = b.length == 0 ? 0 : rnd.nextInt(b.length);
            int expected = b.length;
            for (int i = from; i < b.length; i++) {
                if (b[i] == 10 || b[i] == 13) {
                    expected = i;
                    break;
                }
            }
            assertEquals(expected, ByteSearch.nextOf(b, from, b.length, (byte) 10, (byte) 13));
        }
    }
}
