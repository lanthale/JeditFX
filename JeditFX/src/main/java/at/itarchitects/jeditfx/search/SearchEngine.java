package at.itarchitects.jeditfx.search;

import at.itarchitects.jeditfx.doc.DocumentEncoding;
import at.itarchitects.jeditfx.doc.DocumentSnapshot;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CodingErrorAction;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Searches (and replaces in) a whole document, streamed from disk, and
 * records the lines in which matches start.
 * <p>
 * The search sees the text with its line terminators, so a pattern can match
 * line breaks: in both modes {@code \n} stands for LF, {@code \r} for CR and
 * {@code \t} for a tab ({@code \r\n} for CR/LF); in expert mode the whole
 * {@link Pattern} syntax is available, e.g. {@code \R} for any line break.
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
     * Creates the search pattern: expert mode uses the text as regular
     * expression ({@code ^} and {@code $} match at line breaks), otherwise it
     * is a literal, case insensitive search in which {@code \n}, {@code \r},
     * {@code \t} and {@code \\} are replaced by LF, CR, tab and backslash.
     *
     * @throws java.util.regex.PatternSyntaxException for invalid expressions
     */
    public static Pattern compile(String text, boolean expert) {
        if (expert) {
            return Pattern.compile(text, Pattern.MULTILINE);
        }
        return Pattern.compile(Pattern.quote(unescape(text)), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    /** Replaces the escapes \n, \r, \t and \\ by LF, CR, tab and backslash. */
    public static String unescape(String text) {
        if (text.indexOf('\\') < 0) {
            return text;
        }
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\\' && i + 1 < text.length()) {
                char n = text.charAt(i + 1);
                switch (n) {
                    case 'n' -> c = '\n';
                    case 'r' -> c = '\r';
                    case 't' -> c = '\t';
                    case '\\' -> c = '\\';
                    default -> n = 0;
                }
                if (n != 0) {
                    i++;
                }
            }
            sb.append(c);
        }
        return sb.toString();
    }

    /** A parsed replacement text. */
    public static final class Replacement {

        // String = literal text, Integer = group number, other String in names = named group
        private final List<Object> parts;

        private Replacement(List<Object> parts) {
            this.parts = parts;
        }

        /** The replacement text for a match. */
        public String expand(MatchResult m) {
            StringBuilder sb = new StringBuilder();
            for (Object p : parts) {
                if (p instanceof Integer g) {
                    String v = m.group(g);
                    if (v != null) {
                        sb.append(v);
                    }
                } else if (p instanceof Named n) {
                    String v = m.group(n.name());
                    if (v != null) {
                        sb.append(v);
                    }
                } else {
                    sb.append((String) p);
                }
            }
            return sb.toString();
        }

        private record Named(String name) {

        }
    }

    /**
     * Parses the replacement text. In both modes {@code \n}, {@code \r},
     * {@code \t} and {@code \\} stand for LF, CR, tab and backslash. In
     * expert mode {@code $n} and {@code $\{name\}} insert groups of the
     * match and a backslash quotes the next character (e.g. {@code \$}).
     *
     * @throws IllegalArgumentException for an invalid group reference
     */
    public static Replacement replacement(String text, boolean expert) {
        return replacement(text, expert, null);
    }

    /**
     * Like {@link #replacement(String, boolean)}; group references are
     * checked against the pattern.
     */
    public static Replacement replacement(String text, boolean expert, Pattern pattern) {
        List<Object> parts = new ArrayList<>();
        if (!expert) {
            parts.add(unescape(text));
            return new Replacement(parts);
        }
        int groups = pattern == null ? Integer.MAX_VALUE : pattern.matcher("").groupCount();
        StringBuilder lit = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\\') {
                if (++i >= text.length()) {
                    throw new IllegalArgumentException("Character to be escaped is missing");
                }
                char n = text.charAt(i);
                lit.append(switch (n) {
                    case 'n' -> '\n';
                    case 'r' -> '\r';
                    case 't' -> '\t';
                    default -> n;
                });
            } else if (c == '$') {
                if (++i >= text.length()) {
                    throw new IllegalArgumentException("Illegal group reference: group index is missing");
                }
                Object ref;
                if (text.charAt(i) == '{') {
                    int close = text.indexOf('}', i);
                    if (close < 0) {
                        throw new IllegalArgumentException("Named group reference is missing trailing '}'");
                    }
                    String name = text.substring(i + 1, close);
                    if (pattern != null && !pattern.namedGroups().containsKey(name)) {
                        throw new IllegalArgumentException("No group with name {" + name + "}");
                    }
                    ref = new Replacement.Named(name);
                    i = close;
                } else {
                    if (!Character.isDigit(text.charAt(i))) {
                        throw new IllegalArgumentException("Illegal group reference");
                    }
                    int g = text.charAt(i) - '0';
                    // like Matcher: take more digits as long as the group exists
                    while (i + 1 < text.length() && Character.isDigit(text.charAt(i + 1))) {
                        int g2 = g * 10 + (text.charAt(i + 1) - '0');
                        if (g2 > groups) {
                            break;
                        }
                        g = g2;
                        i++;
                    }
                    if (g > groups) {
                        throw new IllegalArgumentException("No group " + g);
                    }
                    ref = g;
                }
                if (!lit.isEmpty()) {
                    parts.add(lit.toString());
                    lit.setLength(0);
                }
                parts.add(ref);
            } else {
                lit.append(c);
            }
        }
        if (!lit.isEmpty()) {
            parts.add(lit.toString());
        }
        return new Replacement(parts);
    }

    /**
     * Runs the search. Blocking.
     *
     * @return the result or null if cancelled
     */
    public static Result search(DocumentSnapshot doc, Pattern pattern, Progress progress, BooleanSupplier cancelled)
            throws IOException {
        return search(doc, pattern, progress, cancelled, TextStream.DEFAULT_CHUNK, TextStream.KEEP);
    }

    static Result search(DocumentSnapshot doc, Pattern pattern, Progress progress, BooleanSupplier cancelled,
            int chunk, int keep) throws IOException {
        final int[][] buf = {new int[1024]};
        final int[] count = {0};
        final long[] matches = {0};
        final boolean[] truncated = {false};
        TextStream.Handler h = new TextStream.Handler() {
            @Override
            public void text(CharSequence s, int from, int to) {
            }

            @Override
            public void match(Matcher m, int line) {
                if (m.end() == m.start()) {
                    return; // empty matches cannot be selected
                }
                matches[0]++;
                if (count[0] > 0 && buf[0][count[0] - 1] == line) {
                    return;
                }
                if (count[0] < MAX_STORED_LINES) {
                    if (count[0] == buf[0].length) {
                        buf[0] = Arrays.copyOf(buf[0], Math.min(MAX_STORED_LINES, buf[0].length * 2));
                    }
                    buf[0][count[0]++] = line;
                } else {
                    truncated[0] = true;
                }
            }
        };
        boolean done = new TextStream(pattern, h, chunk, keep).run(doc,
                progress == null ? null : (lines, total) -> progress.update(lines, total, matches[0]), cancelled);
        if (!done) {
            return null;
        }
        return new Result(pattern, buf[0], count[0], matches[0], truncated[0]);
    }

    /**
     * Replaces all matches and writes the resulting document, encoded with
     * the document encoding, into the file. Line terminators that are not
     * replaced are kept. Blocking.
     *
     * @return the number of replacements, or null if cancelled (the file is
     * then incomplete)
     */
    public static Long replaceAll(DocumentSnapshot doc, Pattern pattern, Replacement replacement, Path target,
            DocumentEncoding encoding, Progress progress, BooleanSupplier cancelled) throws IOException {
        return replaceAll(doc, pattern, replacement, target, encoding, progress, cancelled,
                TextStream.DEFAULT_CHUNK, TextStream.KEEP);
    }

    static Long replaceAll(DocumentSnapshot doc, Pattern pattern, Replacement replacement, Path target,
            DocumentEncoding encoding, Progress progress, BooleanSupplier cancelled, int chunk, int keep)
            throws IOException {
        CharsetEncoder enc = encoding.charset().newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        final long[] count = {0};
        try (OutputStream os = Files.newOutputStream(target)) {
            if (encoding.bomLength() > 0) {
                os.write(encoding.charset().encode("\uFEFF").array(), 0, encoding.bomLength());
            }
            Writer w = new BufferedWriter(new OutputStreamWriter(os, enc), 1 << 16);
            TextStream.Handler h = new TextStream.Handler() {
                @Override
                public void text(CharSequence s, int from, int to) throws IOException {
                    w.append(s, from, to);
                }

                @Override
                public void match(Matcher m, int line) throws IOException {
                    w.write(replacement.expand(m));
                    count[0]++;
                }
            };
            boolean done;
            try {
                done = new TextStream(pattern, h, chunk, keep).run(doc,
                        progress == null ? null : (lines, total) -> progress.update(lines, total, count[0]),
                        cancelled);
                w.flush();
            } catch (CharacterCodingException ex) {
                throw new IOException("The text contains characters that cannot be stored in "
                        + encoding.charset().name(), ex);
            }
            return done ? count[0] : null;
        }
    }
}
