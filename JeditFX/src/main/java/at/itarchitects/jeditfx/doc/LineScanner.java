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

    /** False: always use the unit loop (for tests). */
    static boolean fastPath = true;

    /**
     * Scans buf[from, to) (to - from must be a multiple of the unit width).
     *
     * @param base file offset of buf[0]
     */
    void feed(byte[] buf, int from, int to, long base, Sink sink) {
        if (w == 1 && fastPath) {
            feedBytes(buf, from, to, base, sink);
            return;
        }
        feedUnits(buf, from, to, base, sink);
    }

    /**
     * Fast path for encodings with one byte per unit (UTF-8, ISO-8859-x,
     * Shift_JIS, ...): bytes that are no line terminator and cannot end a
     * segment are skipped eight at a time ({@link ByteSearch}). Gives exactly
     * the same line ends as {@link #feedUnits}; about 13 times faster in the
     * native image (2.7 GB/s instead of 0.2 GB/s on Apple M-series). The Java
     * Vector API was only about 10 % faster than this, which does not justify
     * the incubator module.
     */
    private void feedBytes(byte[] buf, int from, int to, long base, Sink sink) {
        final byte lf = enc.lfByte();
        final byte cr = enc.crByte();
        int i = from;
        while (i < to) {
            long off = base + i;
            byte c = buf[i];
            if (pendingCR) {
                pendingCR = false;
                if (c == lf) {
                    if (!emit(sink, crAt, off + 1, false)) {
                        return;
                    }
                    i++;
                    continue;
                }
                if (!emit(sink, crAt, off, false)) {
                    return;
                }
            }
            if (c == lf) {
                if (!emit(sink, off, off + 1, false)) {
                    return;
                }
                i++;
                continue;
            }
            if (c == cr) {
                pendingCR = true;
                crAt = off;
                i++;
                continue;
            }
            // an ordinary byte: like feedUnits
            if (soft && units >= SEGMENT_CHARS && enc.isSafeBreak(buf, i)) {
                if (!emit(sink, off, off, true)) {
                    return;
                }
            }
            units++;
            i++;
            // skip ordinary bytes while the line stays below the segment size
            int limit = to;
            if (soft) {
                long room = SEGMENT_CHARS - units;
                if (room <= 0) {
                    continue;
                }
                limit = (int) Math.min(to, i + room);
            }
            int j = ByteSearch.nextOf(buf, i, limit, lf, cr);
            units += j - i;
            i = j;
        }
    }

    private void feedUnits(byte[] buf, int from, int to, long base, Sink sink) {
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
