package at.itarchitects.jeditfx.doc;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import at.itarchitects.jeditfx.search.SearchEngine;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import jfx.incubator.scene.control.richtext.TextPos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for very long lines that are split into soft segments. */
class SoftBreakTest {

    private static final int SEG = LineScanner.SEGMENT_CHARS;

    @TempDir
    Path dir;

    private FileBackedContent load(Path p, DocumentEncoding enc) throws IOException {
        LineIndex idx = new LineIndex(p, enc);
        assertTrue(idx.build(null, () -> false));
        return new FileBackedContent(new OriginalFile(p, enc), idx.snapshot());
    }

    private static List<String> rows(FileBackedContent c) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < c.size(); i++) {
            out.add(c.getText(i));
        }
        return out;
    }

    /** Joins rows to the text of the file (line ends only at real breaks). */
    private static String join(FileBackedContent c, String sep) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < c.size(); i++) {
            sb.append(c.getText(i));
            if (i + 1 < c.size() && !c.isContinued(i)) {
                sb.append(sep);
            }
        }
        return sb.toString();
    }

    private Path save(FileBackedContent c, DocumentEncoding enc, String name) throws IOException {
        Path out = dir.resolve(name);
        DocumentSaver.commit(DocumentSaver.writeTemp(c.snapshot(), out, enc, LineIndex.Terminator.LF, null, () -> false), out);
        return out;
    }

    private static String longText(int chars) {
        String unit = "abcäö€𝄞 "; // includes a surrogate pair
        StringBuilder sb = new StringBuilder();
        while (sb.length() < chars) {
            sb.append(unit);
        }
        return sb.toString();
    }

    @Test
    void utf8LongLineIsSplitSafely() throws IOException {
        String longLine = longText(100_000);
        String text = "first\n" + longLine + "\nlast";
        Path p = dir.resolve("u8.txt");
        Files.writeString(p, text, StandardCharsets.UTF_8);
        DocumentEncoding enc = DocumentEncoding.detect(p);
        FileBackedContent c = load(p, enc);

        assertTrue(c.size() > 5, "long line must be split");
        for (String r : rows(c)) {
            assertTrue(r.getBytes(StandardCharsets.UTF_8).length <= SEG + 4, "row too long");
            assertFalse(r.contains("�"), "broken character");
            assertFalse(!r.isEmpty() && Character.isLowSurrogate(r.charAt(0)), "split inside surrogate pair");
        }
        assertEquals(text, join(c, "\n"));
        assertEquals(3, c.physicalLineCount());
        assertEquals(2, c.physicalLine(c.size() - 1));
        assertEquals(1, c.physicalLine(3));
        // unmodified save is byte identical
        assertArrayEquals(Files.readAllBytes(p), Files.readAllBytes(save(c, enc, "u8-out.txt")));
    }

    @Test
    void utf16LongLineIsSplitSafely() throws IOException {
        String longLine = longText(70_000);
        Path p = dir.resolve("u16.txt");
        byte[] body = ("x\r\n" + longLine + "\r\ny").getBytes(StandardCharsets.UTF_16LE);
        byte[] data = new byte[body.length + 2];
        data[0] = (byte) 0xFF;
        data[1] = (byte) 0xFE;
        System.arraycopy(body, 0, data, 2, body.length);
        Files.write(p, data);
        DocumentEncoding enc = DocumentEncoding.detect(p);
        FileBackedContent c = load(p, enc);
        assertTrue(c.size() > 4);
        for (String r : rows(c)) {
            assertFalse(!r.isEmpty() && Character.isLowSurrogate(r.charAt(0)));
            assertFalse(r.contains("�"));
        }
        assertEquals("x\r\n" + longLine + "\r\ny", join(c, "\r\n"));
        assertArrayEquals(data, Files.readAllBytes(save(c, enc, "u16-out.txt")));
    }

    @Test
    void editsInsideSplitLine() throws IOException {
        String longLine = "x".repeat(40_000);
        Path p = dir.resolve("edit.txt");
        Files.writeString(p, "a\n" + longLine + "\nb\n", StandardCharsets.US_ASCII);
        DocumentEncoding enc = DocumentEncoding.detect(p);
        FileBackedContent c = load(p, enc);
        // rows: a, x*16384, x*16384, x*7232, b, ""
        assertEquals(List.of(1, SEG, SEG, 40_000 - 2 * SEG, 1, 0),
                rows(c).stream().map(String::length).toList());
        assertTrue(c.isContinued(1) && c.isContinued(2) && !c.isContinued(3));

        String expected = "a\n" + longLine + "\nb\n";
        // insert text in the second segment
        c.insertTextSegment(2, 10, "HELLO", null);
        expected = expected.replaceFirst("^(a\\n.{" + (SEG + 10) + "})", "$1HELLO");
        assertEquals(expected, join(c, "\n"));
        // real line break inside the second segment
        c.insertLineBreak(2, 100);
        int at = 2 + SEG + 100;
        expected = expected.substring(0, at) + "\n" + expected.substring(at);
        assertEquals(expected, join(c, "\n"));
        assertEquals(3, c.physicalLine(c.size() - 2)); // row "b" (0-based: a, part 1, part 2, b)
        assertEquals(5, c.physicalLineCount());
        // removing a soft border only merges rows, no character is removed
        int before = c.size();
        c.removeRange(TextPos.ofLeading(1, c.getText(1).length()), TextPos.ofLeading(2, 0));
        assertEquals(before - 1, c.size());
        assertEquals(expected, join(c, "\n"));

        assertEquals(expected, Files.readString(save(c, enc, "edit-out.txt")));
        // the snapshot scan delivers the same rows and flags
        List<String> scanned = new ArrayList<>();
        List<Boolean> flags = new ArrayList<>();
        c.snapshot().scan((i, t, cont) -> {
            scanned.add(t);
            flags.add(cont);
        }, () -> false);
        assertEquals(rows(c), scanned);
        for (int i = 0; i < c.size(); i++) {
            assertEquals(c.isContinued(i), flags.get(i));
        }
    }

    @Test
    void searchFindsMatchAcrossSoftBreakOnce() throws Exception {
        StringBuilder sb = new StringBuilder("x".repeat(50_000));
        sb.replace(SEG - 3, SEG + 3, "NEEDLE"); // crosses the first soft break
        sb.replace(30_000, 30_006, "NEEDLE"); // inside the second row
        Path p = dir.resolve("s.txt");
        Files.writeString(p, "start\n" + sb + "\nNEEDLE end", StandardCharsets.US_ASCII);
        FileBackedContent c = load(p, DocumentEncoding.detect(p));
        SearchEngine.Result r = SearchEngine.search(c.snapshot(), SearchEngine.compile("needle", false), null, () -> false);
        assertEquals(3, r.matchCount());
        assertEquals(1, r.line(0)); // match starts in the first row of the long line
        assertEquals(2, r.line(1));
    }

    @Test
    void copyIgnoresSoftBreaks() throws IOException {
        String longLine = "y".repeat(20_000);
        Path p = dir.resolve("copy.txt");
        Files.writeString(p, longLine + "\nz", StandardCharsets.US_ASCII);
        FileBackedContent c = load(p, DocumentEncoding.detect(p));
        LargeFileModel m = new LargeFileModel(c);
        assertEquals(3, m.size());
        String copied = m.getText(TextPos.ZERO, TextPos.ofLeading(2, 1), "\n");
        assertEquals(longLine + "\nz", copied);
    }

    @Test
    void shortLinesAreNotSplit() throws IOException {
        Path p = dir.resolve("short.txt");
        Files.writeString(p, "a".repeat(SEG) + "\n" + "b".repeat(SEG - 1), Charset.forName("ISO-8859-1"));
        FileBackedContent c = load(p, DocumentEncoding.forFile(p, "ISO-8859-1"));
        assertEquals(2, c.size());
        assertFalse(c.isContinued(0));
    }
}
