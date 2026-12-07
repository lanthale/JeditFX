package at.itarchitects.jeditfx.doc;

/**
 * Finds the ends of display lines in the bytes of a file.
 * <p>
 * Real line terminators are LF, CRLF and CR. In addition, a line that grows
 * longer than {@link #SEGMENT_CHARS} code units is ended <em>virtually</em>
 * (a soft break, no bytes in the file) at the next position where the
 * encoding allows a split. The decision only depends on the bytes since the
 * start of the current display line, so scanning from any display line start
 * always gives the same lines.
 */
final class LineScanner {

    /** Maximum number of code units of a display line before a soft break. */
    static final int SEGMENT_CHARS = 16 * 1024;

    /** Receives line ends. Return false to stop scanning. */
    interface Sink {

        /**
         * @param contentEnd offset behind the line content (before the
         * terminator)
         * @param nextStart offset of the next line
         * @param virtual true for a soft break
         */
        boolean lineEnd(long contentEnd, long nextStart, boolean virtual);
    }

    private final DocumentEncoding enc;
    private final int w;
    private final boolean soft;
    private boolean pendingCR;
    private long crAt;
    private long units;
    private boolean stopped;

    LineScanner(DocumentEncoding enc) {
        this.enc = enc;
        this.w = enc.unitWidth();
        this.soft = enc.canSoftBreak();
    }

    boolean isStopped() {
        return stopped;
    }

    boolean hasPendingCR() {
        return pendingCR;
    }

    /**
     * Scans buf[from, to) (to - from must be a multiple of the unit width).
     *
     * @param base file offset of buf[0]
     */
    void feed(byte[] buf, int from, int to, long base, Sink sink) {
        for (int i = from; i < to; i += w) {
            long off = base + i;
            if (pendingCR) {
                pendingCR = false;
                if (enc.isLF(buf, i)) {
                    if (!emit(sink, crAt, off + w, false)) {
                        return;
                    }
                    continue;
                }
                if (!emit(sink, crAt, off, false)) {
                    return;
                }
            }
            if (enc.isLF(buf, i)) {
                if (!emit(sink, off, off + w, false)) {
                    return;
                }
            } else if (enc.isCR(buf, i)) {
                pendingCR = true;
                crAt = off;
            } else {
                if (soft && units >= SEGMENT_CHARS && enc.isSafeBreak(buf, i)) {
                    if (!emit(sink, off, off, true)) {
                        return;
                    }
                }
                units++;
            }
        }
    }

    /**
     * Ends the scan at the end of the data: a pending CR becomes a line end.
     */
    void finish(long end, Sink sink) {
        if (pendingCR && !stopped) {
            pendingCR = false;
            emit(sink, crAt, end, false);
        }
    }

    private boolean emit(Sink sink, long contentEnd, long nextStart, boolean virtual) {
        units = 0;
        if (!sink.lineEnd(contentEnd, nextStart, virtual)) {
            stopped = true;
            return false;
        }
        return true;
    }
}
