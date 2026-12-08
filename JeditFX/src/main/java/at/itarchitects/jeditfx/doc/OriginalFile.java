package at.itarchitects.jeditfx.doc;

import java.io.Closeable;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.WritableByteChannel;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * Random access to the display lines of the (unmodified) file on disk, using
 * a {@link LineIndex.Snapshot}. All reads are positional, so instances may be
 * used from several threads.
 */
public final class OriginalFile implements Closeable {

    /**
     * Lines of one block; continued.get(i) means line i ends with a soft
     * break, terminators[i] is the {@link #terminatorText(byte) code} of the
     * line terminator of line i.
     */
    public record Block(List<String> lines, BitSet continued, byte[] terminators) {

        /** Line terminator of line i ("" for a soft break or the end of the file). */
        public String terminator(int i) {
            return i < terminators.length ? terminatorText(terminators[i]) : "";
        }
    }

    /** Receives lines read sequentially. */
    @FunctionalInterface
    public interface LineConsumer {

        /**
         * @param terminator the line terminator in the file: "\n", "\r\n",
         * "\r", or "" for a soft break and the end of the file
         */
        void line(String text, boolean continued, String terminator);
    }

    private static final byte TERM_NONE = 0;
    private static final byte TERM_LF = 1;
    private static final byte TERM_CRLF = 2;
    private static final byte TERM_CR = 3;

    static String terminatorText(byte code) {
        return switch (code) {
            case TERM_LF -> "\n";
            case TERM_CRLF -> "\r\n";
            case TERM_CR -> "\r";
            default -> "";
        };
    }

    /** Terminator of a line reported by the {@link LineScanner}. */
    private byte terminatorCode(byte[] buf, long bufBase, long contentEnd, long nextStart, boolean virtual) {
        if (virtual) {
            return TERM_NONE;
        }
        long n = nextStart - contentEnd;
        if (n <= 0) {
            return TERM_NONE;
        }
        if (n > encoding.unitWidth()) {
            return TERM_CRLF;
        }
        return encoding.isLF(buf, (int) (contentEnd - bufBase)) ? TERM_LF : TERM_CR;
    }

    private final Path path;
    private final DocumentEncoding encoding;
    private final FileChannel channel;

    public OriginalFile(Path path, DocumentEncoding encoding) throws IOException {
        this.path = path;
        this.encoding = encoding;
        this.channel = FileChannel.open(path, StandardOpenOption.READ);
    }

    public Path path() {
        return path;
    }

    public DocumentEncoding encoding() {
        return encoding;
    }

    @Override
    public void close() throws IOException {
        channel.close();
    }

    public long fileEnd() throws IOException {
        return channel.size();
    }

    private CharsetDecoder decoder() {
        return encoding.charset().newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE);
    }

    private static String decode(CharsetDecoder dec, byte[] buf, int from, int to) {
        if (to <= from) {
            return "";
        }
        try {
            dec.reset();
            return dec.decode(ByteBuffer.wrap(buf, from, to - from)).toString();
        } catch (java.nio.charset.CharacterCodingException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    /**
     * Reads and decodes the display lines of one block.
     */
    public Block readBlock(LineIndex.Snapshot s, int block) {
        long start = s.checkpoint(block);
        long end = s.blockEnd(block);
        boolean toFileEnd = s.isLastBlockOfFile(block);
        long len = end - start;
        if (len > Integer.MAX_VALUE - 16) {
            throw new UncheckedIOException(new IOException("Line block too large: " + len + " bytes"));
        }
        byte[] buf = new byte[(int) Math.max(len, 0)];
        try {
            readFully(ByteBuffer.wrap(buf), start);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        List<String> lines = new ArrayList<>();
        BitSet cont = new BitSet();
        byte[][] terms = {new byte[64]};
        CharsetDecoder dec = decoder();
        long[] lineStart = {start};
        LineScanner sc = new LineScanner(encoding);
        LineScanner.Sink sink = (contentEnd, nextStart, virtual) -> {
            if (virtual) {
                cont.set(lines.size());
            }
            if (lines.size() == terms[0].length) {
                terms[0] = Arrays.copyOf(terms[0], terms[0].length * 2);
            }
            terms[0][lines.size()] = terminatorCode(buf, start, contentEnd, nextStart, virtual);
            lines.add(decode(dec, buf, (int) (lineStart[0] - start), (int) (contentEnd - start)));
            lineStart[0] = nextStart;
            return true;
        };
        int usable = buf.length - (buf.length % encoding.unitWidth());
        sc.feed(buf, 0, usable, start, sink);
        if (toFileEnd) {
            sc.finish(end, sink);
            // the last line of the file
            lines.add(decode(dec, buf, (int) (lineStart[0] - start), buf.length));
        } else if (sc.hasPendingCR()) {
            // a CR at the very end of the range terminates the last line
            sc.finish(end, sink);
        } else if (lineStart[0] < end) {
            // the range ends at a soft break (it is detected at the next unit)
            cont.set(lines.size());
            lines.add(decode(dec, buf, (int) (lineStart[0] - start), buf.length));
        }
        return new Block(lines, cont, terms[0]);
    }

    private void readFully(ByteBuffer bb, long position) throws IOException {
        long p = position;
        while (bb.hasRemaining()) {
            int r = channel.read(bb, p);
            if (r < 0) {
                break;
            }
            p += r;
        }
    }

    /**
     * Splits text at LF, CRLF and CR. The result always has (number of
     * terminators + 1) elements.
     */
    public static List<String> splitLines(String text) {
        List<String> out = new ArrayList<>();
        int start = 0;
        int n = text.length();
        for (int i = 0; i < n; i++) {
            char c = text.charAt(i);
            if (c == '\n') {
                out.add(text.substring(start, i));
                start = i + 1;
            } else if (c == '\r') {
                out.add(text.substring(start, i));
                if (i + 1 < n && text.charAt(i + 1) == '\n') {
                    i++;
                }
                start = i + 1;
            }
        }
        out.add(text.substring(start));
        return out;
    }

    /**
     * Byte offset of the first character of the given display line.
     */
    public long lineStart(LineIndex.Snapshot s, int line) throws IOException {
        int block = line / LineIndex.BLOCK;
        long off = s.checkpoint(block);
        final int[] remaining = {line % LineIndex.BLOCK};
        if (remaining[0] == 0) {
            return off;
        }
        final long[] result = {-1};
        LineScanner sc = new LineScanner(encoding);
        LineScanner.Sink sink = (contentEnd, nextStart, virtual) -> {
            if (--remaining[0] == 0) {
                result[0] = nextStart;
                return false;
            }
            return true;
        };
        final int w = encoding.unitWidth();
        byte[] arr = new byte[256 * 1024 - (256 * 1024 % w)];
        ByteBuffer bb = ByteBuffer.wrap(arr);
        long pos = off;
        while (true) {
            bb.clear();
            int n = channel.read(bb, pos);
            if (n <= 0) {
                sc.finish(pos, sink);
                if (result[0] >= 0) {
                    return result[0];
                }
                throw new IOException("Line " + line + " not found");
            }
            int usable = n - (n % w);
            if (usable == 0) {
                throw new IOException("Line " + line + " not found");
            }
            sc.feed(arr, 0, usable, pos, sink);
            if (sc.isStopped()) {
                return result[0];
            }
            pos += usable;
        }
    }

    /**
     * Byte offset just behind the content (before the terminator) of a line.
     * For a line ending with a soft break this is the start of the next line.
     *
     * @param nextLineStart start offset of the next display line, or -1 if
     * the line is the last line of the file
     */
    public long contentEnd(long nextLineStart) throws IOException {
        if (nextLineStart < 0) {
            return fileEnd();
        }
        final int w = encoding.unitWidth();
        long p = nextLineStart - w;
        if (p < encoding.bomLength()) {
            return nextLineStart;
        }
        byte[] unit = new byte[w];
        readAt(unit, p);
        if (encoding.isLF(unit, 0)) {
            if (p - w >= encoding.bomLength()) {
                readAt(unit, p - w);
                if (encoding.isCR(unit, 0)) {
                    return p - w;
                }
            }
            return p;
        }
        if (encoding.isCR(unit, 0)) {
            return p;
        }
        return nextLineStart; // soft break
    }

    private void readAt(byte[] dst, long position) throws IOException {
        readFully(ByteBuffer.wrap(dst), position);
    }

    /** Copies raw bytes [from, to) to the target channel. */
    public void copyRaw(long from, long to, WritableByteChannel target) throws IOException {
        long p = from;
        while (p < to) {
            long t = channel.transferTo(p, to - p, target);
            if (t <= 0) {
                ByteBuffer bb = ByteBuffer.allocate((int) Math.min(1 << 20, to - p));
                int r = channel.read(bb, p);
                if (r <= 0) {
                    throw new IOException("Unexpected end of file");
                }
                bb.flip();
                while (bb.hasRemaining()) {
                    target.write(bb);
                }
                t = r;
            }
            p += t;
        }
    }

    /**
     * Reads count display lines sequentially, starting at startLine, with an
     * own file channel (independent of other readers).
     *
     * @return false if cancelled
     */
    public boolean scanLines(LineIndex.Snapshot s, int startLine, int count, LineConsumer consumer,
            BooleanSupplier cancelled) throws IOException {
        if (count <= 0) {
            return true;
        }
        long start = lineStart(s, startLine);
        final int w = encoding.unitWidth();
        final CharsetDecoder dec = decoder();
        try (FileChannel ch = FileChannel.open(path, StandardOpenOption.READ)) {
            byte[][] buf = {new byte[4 * 1024 * 1024 - (4 * 1024 * 1024 % w)]};
            long base = start;           // file offset of buf[0]
            final long[] lineStart = {start};
            final int[] left = {count};
            int filled = 0;              // bytes in buf
            int scanned = 0;             // bytes already fed to the scanner
            LineScanner sc = new LineScanner(encoding);
            long pos = start;
            while (left[0] > 0) {
                if (cancelled.getAsBoolean()) {
                    return false;
                }
                if (filled == buf[0].length) {
                    // make room: drop the bytes before the current line start
                    int keep = (int) (lineStart[0] - base);
                    int rest = filled - keep;
                    if (keep == 0) {
                        buf[0] = Arrays.copyOf(buf[0], buf[0].length * 2); // very long line
                    } else {
                        System.arraycopy(buf[0], keep, buf[0], 0, rest);
                        base += keep;
                        filled = rest;
                        scanned -= keep;
                    }
                }
                ByteBuffer bb = ByteBuffer.wrap(buf[0], filled, buf[0].length - filled);
                int r = ch.read(bb, pos);
                final byte[] b = buf[0];
                final long bs = base;
                LineScanner.Sink sink = (contentEnd, nextStart, virtual) -> {
                    consumer.line(decode(dec, b, (int) (lineStart[0] - bs), (int) (contentEnd - bs)), virtual,
                            terminatorText(terminatorCode(b, bs, contentEnd, nextStart, virtual)));
                    lineStart[0] = nextStart;
                    return --left[0] > 0;
                };
                if (r < 0) {
                    int usable = filled - ((filled - scanned) % w);
                    sc.feed(b, scanned, usable, bs, sink);
                    if (left[0] > 0 && !sc.isStopped()) {
                        sc.finish(bs + filled, sink);
                    }
                    if (left[0] > 0) {
                        // last line of the file
                        consumer.line(decode(dec, b, (int) (lineStart[0] - bs), filled), false, "");
                        left[0]--;
                    }
                    return true;
                }
                pos += r;
                filled += r;
                int usable = filled - ((filled - scanned) % w);
                sc.feed(b, scanned, usable, bs, sink);
                scanned = usable;
            }
            return true;
        }
    }
}
