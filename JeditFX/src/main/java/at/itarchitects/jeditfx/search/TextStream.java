package at.itarchitects.jeditfx.search;

import at.itarchitects.jeditfx.doc.DocumentSnapshot;
import java.io.IOException;
import java.util.Arrays;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Applies a regular expression to the whole text of a document, including
 * the line terminators, without loading the document into memory.
 * <p>
 * The text ({@link DocumentSnapshot#scanText}) is collected in chunks. A
 * match is only accepted when it starts at least {@link #KEEP} characters
 * before the end of the collected text (unless the end of the document is
 * reached), the remaining text is carried over to the next chunk. Some text
 * before the current position stays available for look-behind and line
 * anchors. A match that is longer than {@link #KEEP} characters may therefore
 * not be found.
 */
final class TextStream {

    /** Receives the accepted matches and the text between them. */
    interface Handler {

        /** Text without match, in document order. */
        void text(CharSequence s, int from, int to) throws IOException;

        /**
         * A match.
         *
         * @param line display line where the match starts
         */
        void match(Matcher m, int line) throws IOException;
    }

    /** Progress callback: lines read, total lines. */
    interface Progress {

        void update(long linesDone, long totalLines);
    }

    static final int DEFAULT_CHUNK = 4 * 1024 * 1024;
    static final int KEEP = 1024 * 1024;
    private static final int CONTEXT = 4 * 1024;
    /** Above this size matches touching the end of the text are accepted anyway. */
    private static final int MAX_WINDOW = 16 * 1024 * 1024;

    private final Pattern pattern;
    private final Handler handler;
    private final int chunk;
    private final int keep;

    private final StringBuilder buf = new StringBuilder();
    /** Buffer offsets of the line starts, lineStarts[i] belongs to line firstLine + i. */
    private int[] lineStarts = new int[1024];
    private int lineCount;
    private int firstLine;
    /** Text before this offset has been passed to the handler. */
    private int written;
    /** The next search starts here. */
    private int resume;
    private IOException failure;

    TextStream(Pattern pattern, Handler handler) {
        this(pattern, handler, DEFAULT_CHUNK, KEEP);
    }

    /** For tests: small chunks. */
    TextStream(Pattern pattern, Handler handler, int chunk, int keep) {
        this.pattern = pattern;
        this.handler = handler;
        this.chunk = chunk;
        this.keep = keep;
    }

    /**
     * Runs the pattern over the document.
     *
     * @return false if cancelled
     */
    boolean run(DocumentSnapshot doc, Progress progress, BooleanSupplier cancelled)
            throws IOException {
        final long total = doc.lineCount();
        final long[] lastReport = {System.nanoTime()};
        boolean done = doc.scanText((line, text, terminator) -> {
            if (failure != null) {
                return;
            }
            if (lineCount == lineStarts.length) {
                lineStarts = Arrays.copyOf(lineStarts, lineStarts.length * 2);
            }
            if (lineCount == 0) {
                firstLine = line;
            }
            lineStarts[lineCount++] = buf.length();
            buf.append(text).append(terminator);
            if (buf.length() - resume >= chunk + keep) {
                try {
                    process(false);
                } catch (IOException ex) {
                    failure = ex;
                }
            }
            if (progress != null && (line & 0xFFF) == 0) {
                long now = System.nanoTime();
                if (now - lastReport[0] > 100_000_000L) {
                    lastReport[0] = now;
                    progress.update(line, total);
                }
            }
        }, () -> failure != null || cancelled.getAsBoolean());
        if (failure != null) {
            throw failure;
        }
        if (!done) {
            return false;
        }
        process(true);
        if (progress != null) {
            progress.update(total, total);
        }
        return true;
    }

    private void process(boolean atEnd) throws IOException {
        int len = buf.length();
        int limit = atEnd ? len : len - keep;
        boolean waitForMore = false;
        if (resume <= len) {
            Matcher m = pattern.matcher(buf);
            m.useTransparentBounds(true);
            m.useAnchoringBounds(false);
            m.region(resume, len);
            while (m.find()) {
                int s = m.start();
                if (!atEnd) {
                    if (s >= limit) {
                        break;
                    }
                    if (m.hitEnd() && len < MAX_WINDOW) {
                        // the match might change with more text
                        resume = s;
                        waitForMore = true;
                        break;
                    }
                }
                if (s > written) {
                    handler.text(buf, written, s);
                }
                handler.match(m, lineOf(s));
                written = m.end();
                resume = m.end() == s ? s + 1 : m.end();
                if (resume > len) {
                    break;
                }
            }
            if (!atEnd && !waitForMore && resume < limit) {
                // no match starts before limit (it would be longer than keep)
                resume = limit;
            }
        }
        int flush = Math.min(Math.max(resume, written), len);
        if (atEnd) {
            flush = len;
        }
        if (flush > written) {
            handler.text(buf, written, flush);
            written = flush;
        }
        if (!atEnd) {
            compact();
        }
    }

    /** Drops text that is no longer needed (keeps some context). */
    private void compact() {
        int drop = Math.min(written, resume) - CONTEXT;
        if (drop <= chunk / 2) {
            return;
        }
        buf.delete(0, drop);
        written -= drop;
        resume -= drop;
        // keep the line containing the first remaining character
        int first = 0;
        while (first + 1 < lineCount && lineStarts[first + 1] <= drop) {
            first++;
        }
        int n = lineCount - first;
        for (int i = 0; i < n; i++) {
            lineStarts[i] = lineStarts[first + i] - drop;
        }
        lineCount = n;
        firstLine += first;
    }

    /** Display line containing the buffer offset. */
    private int lineOf(int offset) {
        int i = Arrays.binarySearch(lineStarts, 0, lineCount, offset);
        if (i < 0) {
            i = -i - 2;
        } else {
            // empty lines share the offset: the last of them
            while (i + 1 < lineCount && lineStarts[i + 1] == offset) {
                i++;
            }
        }
        return firstLine + Math.max(i, 0);
    }
}
