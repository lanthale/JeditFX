package at.itarchitects.jeditfx.search;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import at.itarchitects.jeditfx.doc.DocumentEncoding;
import at.itarchitects.jeditfx.doc.FileBackedContent;
import at.itarchitects.jeditfx.doc.LineIndex;
import at.itarchitects.jeditfx.doc.OriginalFile;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReplaceTest {

    @TempDir
    Path dir;

    private int files;

    private FileBackedContent load(byte[] data) throws IOException {
        Path p = dir.resolve("in" + (files++) + ".txt");
        Files.write(p, data);
        DocumentEncoding enc = DocumentEncoding.detect(p);
        LineIndex idx = new LineIndex(p, enc);
        assertTrue(idx.build(null, () -> false));
        return new FileBackedContent(new OriginalFile(p, enc), idx.snapshot());
    }

    private FileBackedContent load(String text) throws IOException {
        return load(text.getBytes(StandardCharsets.UTF_8));
    }

    private byte[] replace(FileBackedContent c, String find, String with, boolean expert, int chunk, int keep)
            throws IOException {
        Pattern p = SearchEngine.compile(find, expert);
        Path out = dir.resolve("out" + (files++) + ".txt");
        DocumentEncoding enc = c.original() != null ? c.original().encoding()
                : new DocumentEncoding(StandardCharsets.UTF_8, 0);
        Long n = SearchEngine.replaceAll(c.snapshot(), p, SearchEngine.replacement(with, expert, p), out, enc,
                null, () -> false, chunk, keep);
        assertTrue(n != null);
        return Files.readAllBytes(out);
    }

    private String replace(FileBackedContent c, String find, String with, boolean expert) throws IOException {
        return new String(replace(c, find, with, expert, TextStream.DEFAULT_CHUNK, TextStream.KEEP),
                StandardCharsets.UTF_8);
    }

    @Test
    void crlfToLf() throws IOException {
        // the user types \r\n and \n
        assertEquals("a\nb\nc", replace(load("a\r\nb\r\nc"), "\\r\\n", "\\n", false));
        assertEquals("a\nb\n", replace(load("a\r\nb\r\n"), "\\r\\n", "\\n", false));
    }

    @Test
    void lfToCrlf() throws IOException {
        assertEquals("a\r\nb\r\n", replace(load("a\nb\n"), "\\n", "\\r\\n", false));
    }

    @Test
    void untouchedTerminatorsAreKept() throws IOException {
        assertEquals("a\nb\nc\rd", replace(load("a\r\nb\nc\rd"), "\\r\\n", "\\n", false));
        // expert: \R is any line break
        assertEquals("a\nb\nc\nd", replace(load("a\r\nb\nc\rd"), "\\R", "\\n", true));
        // joining lines
        assertEquals("a b c", replace(load("a\r\nb\nc"), "\\R", " ", true));
    }

    @Test
    void literalTextIsCaseInsensitiveAndNoRegex() throws IOException {
        assertEquals("x.b x", replace(load("a.b A"), "A", "x", false));
        assertEquals("- axb", replace(load("a.b axb"), "a.b", "-", false));
        assertEquals("$1 [x]", replace(load("a [x]"), "a", "$1", false));
    }

    @Test
    void groupsAndAnchors() throws IOException {
        assertEquals("b=a\nd=c", replace(load("a=b\nc=d"), "(\\w)=(\\w)", "$2=$1", true));
        assertEquals("> a\r\n> b\n", replace(load("a\r\nb\n"), "^", "> ", true));
        assertEquals("a;\r\nb;", replace(load("a\r\nb"), "$", ";", true));
        assertEquals("x$y", replace(load("x-y"), "-", "\\$", true));
        assertEquals("k:v", replace(load("k=v"), "(?<key>\\w)=", "${key}:", true));
        Pattern p = SearchEngine.compile("(a)", true);
        assertThrows(IllegalArgumentException.class, () -> SearchEngine.replacement("$2", true, p));
    }

    /** Streaming in small chunks gives the same result as a regex over the whole text. */
    @Test
    void chunkBordersGiveSameResultAsWholeText() throws IOException {
        String[] tokens = {"a", "b", "ab", "\r\n", "\n", "\r", " ", "x", "abc"};
        String[][] cases = {
            {"a\\R+b", "<$0>"}, {"^b", "B"}, {"b$", "B"}, {"(a)(b)", "$2$1"}, {"x*", "-"},
            {"\\r\\n", "\\n"}, {"(?<=a)b", "_"}, {"b(?=\\r)", "|"}, {"\\s+", " "}};
        Random rnd = new Random(42);
        for (int round = 0; round < 6; round++) {
            StringBuilder sb = new StringBuilder();
            int size = round < 3 ? 300 : 12_000;
            while (sb.length() < size) {
                sb.append(tokens[rnd.nextInt(tokens.length)]);
            }
            String text = sb.toString();
            FileBackedContent c = load(text);
            for (String[] cs : cases) {
                Pattern p = Pattern.compile(cs[0], Pattern.MULTILINE);
                String expected = p.matcher(text).replaceAll(cs[1].replace("\\n", "\n"));
                for (int chunk : new int[]{7, 64, 1000}) {
                    String got = new String(replace(c, cs[0], cs[1], true, chunk, 16), StandardCharsets.UTF_8);
                    assertEquals(expected, got, cs[0] + " chunk " + chunk + " round " + round);
                }
            }
        }
    }

    @Test
    void editedLinesUseTheSeparator() throws IOException {
        FileBackedContent c = load("l1\r\nl2\r\nl3");
        c.insertTextSegment(1, 0, "X", null);
        assertEquals("\r\n", c.terminator(0));
        assertEquals("\r\n", c.terminator(1));
        assertEquals("", c.terminator(2));
        assertEquals("l1\nXl2\nl3", replace(c, "\\r\\n", "\\n", false));
        // a new line break in the editor is written with the separator
        c.insertLineBreak(2, 1);
        assertEquals("l1|Xl2|l|3", replace(c, "\\R", "|", true));
    }

    @Test
    void softBreaksHaveNoTerminator() throws IOException {
        StringBuilder sb = new StringBuilder();
        while (sb.length() < 40_000) {
            sb.append("0123456789");
        }
        String longLine = sb.toString();
        FileBackedContent c = load(longLine + "\nend");
        assertTrue(c.size() > 2);
        assertEquals("", c.terminator(0));
        assertEquals(longLine + "|end", replace(c, "\\R", "|", true));
        // a match across the soft break is found and replaced
        int cut = c.getText(0).length();
        String around = longLine.substring(cut - 3, cut + 3);
        assertEquals(longLine.replace(around, "#") + "\nend", replace(c, around, "#", false));
    }

    @Test
    void utf16WithBom() throws IOException {
        Charset cs = StandardCharsets.UTF_16LE;
        byte[] bom = {(byte) 0xFF, (byte) 0xFE};
        byte[] body = "a\r\nb\r\nä".getBytes(cs);
        byte[] data = new byte[bom.length + body.length];
        System.arraycopy(bom, 0, data, 0, 2);
        System.arraycopy(body, 0, data, 2, body.length);
        FileBackedContent c = load(data);
        byte[] out = replace(c, "\\r\\n", "\\n", false, TextStream.DEFAULT_CHUNK, TextStream.KEEP);
        byte[] expBody = "a\nb\nä".getBytes(cs);
        byte[] expected = new byte[2 + expBody.length];
        System.arraycopy(bom, 0, expected, 0, 2);
        System.arraycopy(expBody, 0, expected, 2, expBody.length);
        assertArrayEquals(expected, out);
    }

    @Test
    void unmappableReplacementFails() throws IOException {
        Path p = dir.resolve("latin.txt");
        Files.write(p, "abc".getBytes(StandardCharsets.ISO_8859_1));
        DocumentEncoding enc = new DocumentEncoding(StandardCharsets.ISO_8859_1, 0);
        LineIndex idx = new LineIndex(p, enc);
        idx.build(null, () -> false);
        FileBackedContent c = new FileBackedContent(new OriginalFile(p, enc), idx.snapshot());
        Pattern pat = SearchEngine.compile("b", false);
        assertThrows(IOException.class, () -> SearchEngine.replaceAll(c.snapshot(), pat,
                SearchEngine.replacement("€", false), dir.resolve("o.txt"), enc, null, () -> false));
    }

    @Test
    void searchAcrossLineBreaks() throws IOException {
        FileBackedContent c = load("a\r\nb\r\na\nb");
        SearchEngine.Result r = SearchEngine.search(c.snapshot(), SearchEngine.compile("\\r\\n", false),
                null, () -> false);
        assertEquals(2, r.matchCount());
        assertEquals(0, r.line(0));
        assertEquals(1, r.line(1));
        r = SearchEngine.search(c.snapshot(), SearchEngine.compile("a\\Rb", true), null, () -> false);
        assertEquals(2, r.matchCount());
        assertEquals(2, r.line(1));
        // small chunks
        r = SearchEngine.search(c.snapshot(), SearchEngine.compile("a\\Rb", true), null, () -> false, 3, 4);
        assertEquals(2, r.matchCount());
    }

    @Test
    void unescape() {
        assertEquals("a\r\nb\t\\n", SearchEngine.unescape("a\\r\\nb\\t\\\\n"));
        assertEquals("\\x", SearchEngine.unescape("\\x"));
        Matcher m = Pattern.compile("(b)").matcher("abc");
        assertTrue(m.find());
        assertEquals("[b]\n", SearchEngine.replacement("[$1]\\n", true).expand(m));
        assertEquals("[$1]\n", SearchEngine.replacement("[$1]\\n", false).expand(m));
    }
}
