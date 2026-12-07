package at.itarchitects.jeditfx.doc;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.function.BooleanSupplier;

/**
 * Sparse index of the display lines of a text file.
 * <p>
 * The file is scanned once with a {@link LineScanner}. Only the start offset
 * of every {@link #BLOCK}th display line is kept (plus the number of soft
 * breaks before it), so the memory needed is about 12 bytes per 256 lines,
 * independent of the file size. The scan publishes immutable
 * {@link Snapshot}s while it runs, which allows the editor to display the
 * already indexed part of a file immediately.
 * <p>
 * Display lines are physical lines, except that lines longer than
 * {@link LineScanner#SEGMENT_CHARS} are split into several display lines by
 * soft (virtual) breaks.
 */
public final class LineIndex {

    /** Number of display lines per checkpoint / per cache block. */
    public static final int BLOCK = 256;

    private static final int BUFFER_SIZE = 4 * 1024 * 1024;

    /** Line terminator kinds. */
    public enum Terminator {
        LF("\n"), CRLF("\r\n"), CR("\r");

        private final String text;

        Terminator(String text) {
            this.text = text;
        }

        public String text() {
            return text;
        }
    }

    /** Receives progress updates of the scan. */
    @FunctionalInterface
    public interface ProgressListener {

        void progress(Snapshot snapshot, long bytesScanned, long fileSize);
    }

    /**
     * Immutable view of the index state.
     *
     * @param checkpoints start offsets of display lines 0, BLOCK, 2*BLOCK, ...
     * (only the first checkpointCount entries are valid; entries are never
     * changed once published)
     * @param virtualBefore number of soft breaks before each checkpoint line
     * @param checkpointCount number of valid checkpoints
     * @param completedLines number of display lines whose end is known
     * @param virtualBreaks number of soft breaks among the completed lines
     * @param tailStart start offset of the line after the last completed one
     * @param fileSize size of the file (bytes scanned so far while running)
     * @param finished true when the whole file was scanned
     * @param terminator first real line terminator found, null if none
     * @param truncated true if scanning stopped because the file has more
     * display lines than the editor can address; only the first
     * completedLines lines are available and the document is read-only
     */
    public record Snapshot(long[] checkpoints, int[] virtualBefore, int checkpointCount, int completedLines,
            int virtualBreaks, long tailStart, long fileSize, boolean finished, Terminator terminator,
            boolean truncated) {

        /**
         * True when scanning has ended: the whole file was read, or it was
         * stopped at the row limit ({@link #truncated()}).
         */
        public boolean done() {
            return finished || truncated;
        }

        /**
         * Number of display lines: while scanning only complete lines, once
         * finished all lines including the last (possibly empty) one.
         */
        public int lineCount() {
            return finished ? completedLines + 1 : completedLines;
        }

        /** Number of real (physical) lines. */
        public int physicalLineCount() {
            return lineCount() - virtualBreaks;
        }

        public long checkpoint(int block) {
            return checkpoints[block];
        }

        /** Number of soft breaks before the first line of the block. */
        public int virtualBefore(int block) {
            return virtualBefore[block];
        }

        /** Byte offset where the given block ends (exclusive). */
        public long blockEnd(int block) {
            if (block + 1 < checkpointCount) {
                return checkpoints[block + 1];
            }
            return finished ? fileSize : tailStart;
        }

        /** True if the block can no longer change. */
        public boolean isBlockComplete(int block) {
            return block + 1 < checkpointCount || finished;
        }

        /** True if the block reaches up to the end of the file. */
        public boolean isLastBlockOfFile(int block) {
            return finished && block + 1 >= checkpointCount;
        }
    }

    private final Path file;
    private final DocumentEncoding encoding;
    private volatile Snapshot snapshot;

    // scan state
    private long[] checkpoints;
    private int[] virtualBefore;
    private int cpCount;
    private int completed;
    private int virtualCount;
    private long tailStart;
    private Terminator first;

    public LineIndex(Path file, DocumentEncoding encoding) {
        this.file = file;
        this.encoding = encoding;
        int bom = encoding.bomLength();
        this.snapshot = new Snapshot(new long[]{bom}, new int[]{0}, 1, 0, 0, bom, bom, false, null, false);
    }

    /**
     * Maximum number of display lines. The editor addresses lines with int,
     * so a file with more lines is only shown up to this limit (read-only).
     * Can be lowered with the system property {@code jeditfx.maxRows} (tests).
     */
    public static final int DEFAULT_MAX_ROWS = Integer.MAX_VALUE - 1;

    private int maxRows = Integer.getInteger("jeditfx.maxRows", DEFAULT_MAX_ROWS);

    /** Sets the row limit (for tests). */
    public void setMaxRows(int maxRows) {
        this.maxRows = Math.max(1, Math.min(maxRows, DEFAULT_MAX_ROWS));
    }

    public Path file() {
        return file;
    }

    public DocumentEncoding encoding() {
        return encoding;
    }

    public Snapshot snapshot() {
        return snapshot;
    }

    /**
     * Scans the file. Blocking, to be called from a background thread.
     *
     * @return false if cancelled
     */
    public boolean build(ProgressListener listener, BooleanSupplier cancelled) throws IOException {
        final int w = encoding.unitWidth();
        final int bom = encoding.bomLength();
        checkpoints = new long[1024];
        virtualBefore = new int[1024];
        checkpoints[0] = bom;
        cpCount = 1;
        completed = 0;
        virtualCount = 0;
        tailStart = bom;
        first = null;
        final boolean[] truncated = {false};

        LineScanner scanner = new LineScanner(encoding);
        LineScanner.Sink sink = (contentEnd, nextStart, virtual) -> {
            if (completed >= maxRows) {
                // one more line than the editor can address: stop here
                truncated[0] = true;
                return false;
            }
            if (first == null && !virtual) {
                long len = nextStart - contentEnd;
                first = len == w ? (isLfAt(contentEnd) ? Terminator.LF : Terminator.CR) : Terminator.CRLF;
            }
            completed++;
            if (virtual) {
                virtualCount++;
            }
            tailStart = nextStart;
            if (completed % BLOCK == 0) {
                if (cpCount == checkpoints.length) {
                    checkpoints = Arrays.copyOf(checkpoints, cpCount * 2);
                    virtualBefore = Arrays.copyOf(virtualBefore, cpCount * 2);
                }
                checkpoints[cpCount] = nextStart;
                virtualBefore[cpCount] = virtualCount;
                cpCount++;
            }
            return true;
        };

        try (FileChannel ch = FileChannel.open(file, StandardOpenOption.READ)) {
            this.channelForTerminator = ch;
            long total = ch.size();
            byte[] arr = new byte[BUFFER_SIZE - (BUFFER_SIZE % w)];
            ByteBuffer bb = ByteBuffer.wrap(arr);
            long pos = bom; // file offset of arr[0]
            int carry = 0;
            ch.position(bom);
            while (true) {
                if (cancelled.getAsBoolean()) {
                    return false;
                }
                bb.clear();
                bb.position(carry);
                int read = ch.read(bb);
                int n = carry + Math.max(read, 0);
                int usable = n - (n % w);
                this.currentBuf = arr;
                this.currentBase = pos;
                scanner.feed(arr, 0, usable, pos, sink);
                if (truncated[0]) {
                    snapshot = new Snapshot(checkpoints, virtualBefore, cpCount, completed, virtualCount,
                            tailStart, tailStart, false, first, true);
                    if (listener != null) {
                        listener.progress(snapshot, Math.max(total, pos), Math.max(total, pos));
                    }
                    return true;
                }
                carry = n - usable;
                if (carry > 0) {
                    System.arraycopy(arr, usable, arr, 0, carry);
                }
                pos += usable;
                if (read < 0) {
                    long end = pos + carry;
                    scanner.finish(end, sink);
                    snapshot = truncated[0]
                            ? new Snapshot(checkpoints, virtualBefore, cpCount, completed, virtualCount,
                                    tailStart, tailStart, false, first, true)
                            : new Snapshot(checkpoints, virtualBefore, cpCount, completed, virtualCount,
                                    tailStart, end, true, first, false);
                    if (listener != null) {
                        listener.progress(snapshot, end, Math.max(total, end));
                    }
                    return true;
                }
                snapshot = new Snapshot(checkpoints, virtualBefore, cpCount, completed, virtualCount,
                        tailStart, pos, false, first, false);
                if (listener != null) {
                    listener.progress(snapshot, pos, Math.max(total, pos));
                }
            }
        } finally {
            channelForTerminator = null;
            currentBuf = null;
        }
    }

    // helpers to classify the first terminator (LF vs. CR) of the file
    private FileChannel channelForTerminator;
    private byte[] currentBuf;
    private long currentBase;

    private boolean isLfAt(long offset) {
        long i = offset - currentBase;
        if (currentBuf != null && i >= 0 && i + encoding.unitWidth() <= currentBuf.length) {
            return encoding.isLF(currentBuf, (int) i);
        }
        try {
            byte[] unit = new byte[encoding.unitWidth()];
            channelForTerminator.read(ByteBuffer.wrap(unit), offset);
            return encoding.isLF(unit, 0);
        } catch (IOException | RuntimeException ex) {
            return true;
        }
    }
}
