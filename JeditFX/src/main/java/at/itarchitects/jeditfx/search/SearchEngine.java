package at.itarchitects.jeditfx.search;

import at.itarchitects.jeditfx.doc.DocumentSnapshot;
import java.io.IOException;
import java.util.Arrays;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Searches a whole document (streamed from disk) and records the lines that
 * contain matches.
 */
public final class SearchEngine {

    /** Maximum number of matching lines kept for navigation. */
    public static final int MAX_STORED_LINES = 20_000_000;

    /** Progress callback (lines done, total lines, matches so far). */
    @FunctionalInterface
    public interface Progress {

        void update(long linesDone, long totalLines, long matches);
    }

    /** Result of a search. Line numbers are sorted ascending. */
    public static final class Result {

        private final Pattern pattern;
        private final int[] lines;
        private final int lineCount;
        private final long matchCount;
        private final boolean truncated;

        Result(Pattern pattern, int[] lines, int lineCount, long matchCount, boolean truncated) {
            this.pattern = pattern;
            this.lines = lines;
            this.lineCount = lineCount;
            this.matchCount = matchCount;
            this.truncated = truncated;
        }

        public Pattern pattern() {
            return pattern;
        }

        public long matchCount() {
            return matchCount;
        }

        public int matchingLineCount() {
            return lineCount;
        }

        public boolean isTruncated() {
            return truncated;
        }

        public int line(int i) {
            return lines[i];
        }

        /** First matching line strictly greater than line, or -1. */
        public int nextLine(int line) {
            int i = Arrays.binarySearch(lines, 0, lineCount, line + 1);
            if (i < 0) {
                i = -i - 1;
            }
            return i < lineCount ? lines[i] : -1;
        }

        /** Last matching line strictly smaller than line, or -1. */
        public int previousLine(int line) {
            int i = Arrays.binarySearch(lines, 0, lineCount, line);
            if (i < 0) {
                i = -i - 1;
            }
            return i - 1 >= 0 ? lines[i - 1] : -1;
        }
    }

    private SearchEngine() {
    }

    /**
     * Creates the search pattern like the original JeditFX search: expert
     * mode uses the text as regular expression, otherwise it is a literal,
     * case insensitive search.
     *
     * @throws java.util.regex.PatternSyntaxException for invalid expressions
     */
    public static Pattern compile(String text, boolean expert) {
        if (expert) {
            return Pattern.compile(text);
        }
        return Pattern.compile(Pattern.quote(text), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    /**
     * Runs the search. Blocking.
     *
     * @return the result or null if cancelled
     */
    public static Result search(DocumentSnapshot doc, Pattern pattern, Progress progress, BooleanSupplier cancelled)
            throws IOException {
        final int total = doc.lineCount();
        final int[][] buf = {new int[1024]};
        final int[] count = {0};
        final long[] matches = {0};
        final boolean[] truncated = {false};
        final Matcher m = pattern.matcher("");
        final long[] lastReport = {System.nanoTime()};
        // a line is evaluated when the next one is known, so that matches
        // crossing a soft break (line continues in the next row) are found
        final String[] prev = {null};
        final boolean[] prevCont = {false};
        final int[] prevLine = {-1};
        java.util.function.BiConsumer<String, String> eval = (text, next) -> {
            int len = text.length();
            String joined = next != null ? text + next : text;
            m.reset(joined);
            int found = 0;
            while (m.find()) {
                if (next != null && m.start() >= len && len > 0) {
                    break; // belongs to the next row
                }
                found++;
            }
            if (found > 0) {
                matches[0] += found;
                if (count[0] < MAX_STORED_LINES) {
                    if (count[0] == buf[0].length) {
                        buf[0] = Arrays.copyOf(buf[0], Math.min(MAX_STORED_LINES, buf[0].length * 2));
                    }
                    buf[0][count[0]++] = prevLine[0];
                } else {
                    truncated[0] = true;
                }
            }
        };
        boolean done = doc.scan((line, text, continued) -> {
            if (prev[0] != null) {
                eval.accept(prev[0], prevCont[0] ? text : null);
            }
            prev[0] = text;
            prevCont[0] = continued;
            prevLine[0] = line;
            if (progress != null && (line & 0xFFF) == 0) {
                long now = System.nanoTime();
                if (now - lastReport[0] > 100_000_000L) {
                    lastReport[0] = now;
                    progress.update(line, total, matches[0]);
                }
            }
        }, cancelled);
        if (done && prev[0] != null) {
            eval.accept(prev[0], null);
        }
        if (!done) {
            return null;
        }
        if (progress != null) {
            progress.update(total, total, matches[0]);
        }
        return new Result(pattern, buf[0], count[0], matches[0], truncated[0]);
    }
}
