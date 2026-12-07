package at.itarchitects.jeditfx.doc;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DocumentTest {

    @TempDir
    Path dir;

    private record Doc(FileBackedContent content, LineIndex index, OriginalFile original, DocumentEncoding enc) {

    }

    private Doc load(Path file) throws IOException {
        DocumentEncoding enc = DocumentEncoding.detect(file);
        return load(file, enc);
    }

    private Doc load(Path file, DocumentEncoding enc) throws IOException {
        LineIndex idx = new LineIndex(file, enc);
        assertTrue(idx.build(null, () -> false));
        OriginalFile of = new OriginalFile(file, enc);
        return new Doc(new FileBackedContent(of, idx.snapshot()), idx, of, enc);
    }

    private static List<String> lines(FileBackedContent c) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < c.size(); i++) {
            out.add(c.getText(i));
        }
        return out;
    }

    private Path write(String name, byte[] data) throws IOException {
        Path p = dir.resolve(name);
        Files.write(p, data);
        return p;
    }

    private Path write(String name, String text, Charset cs) throws IOException {
        return write(name, text.getBytes(cs));
    }

    @ParameterizedTest
    @ValueSource(strings = {"\n", "\r\n", "\r"})
    void indexesLineEndings(String eol) throws IOException {
        StringBuilder sb = new StringBuilder();
        List<String> expected = new ArrayList<>();
        for (int i = 0; i < 1000; i++) {
            String l = "line " + i + (i % 7 == 0 ? "" : " äöü €");
            expected.add(l);
            sb.append(l).append(eol);
        }
        expected.add("");
        Doc d = load(write("t.txt", sb.toString(), StandardCharsets.UTF_8));
        assertEquals(1001, d.content().size());
        assertEquals(expected, lines(d.content()));
        assertEquals(eol, d.index().snapshot().terminator().text());
        assertEquals(StandardCharsets.UTF_8, d.enc().charset());
    }

    @Test
    void emptyFileHasOneLine() throws IOException {
        Doc d = load(write("e.txt", new byte[0]));
        assertEquals(1, d.content().size());
        assertEquals("", d.content().getText(0));
    }

    @Test
    void noTrailingNewline() throws IOException {
        Doc d = load(write("n.txt", "a\nb\r\nc", StandardCharsets.US_ASCII));
        assertEquals(List.of("a", "b", "c"), lines(d.content()));
    }

    @Test
    void emptyLinesAndMixedTerminators() throws IOException {
        Doc d = load(write("m.txt", "\n\r\n\r\rx\n", StandardCharsets.US_ASCII));
        assertEquals(List.of("", "", "", "", "x", ""), lines(d.content()));
    }

    @Test
    void utf16WithBom() throws IOException {
        byte[] body = "eins\nzwei\r\ndrei".getBytes(StandardCharsets.UTF_16LE);
        byte[] data = new byte[body.length + 2];
        data[0] = (byte) 0xFF;
        data[1] = (byte) 0xFE;
        System.arraycopy(body, 0, data, 2, body.length);
        Path p = write("u16.txt", data);
        Doc d = load(p);
        assertEquals(StandardCharsets.UTF_16LE, d.enc().charset());
        assertEquals(List.of("eins", "zwei", "drei"), lines(d.content()));
        // round trip with edit
        d.content().insertTextSegment(1, 4, "!", null);
        Path out = dir.resolve("u16-out.txt");
        Path tmp = DocumentSaver.writeTemp(d.content().snapshot(), out, d.enc(), LineIndex.Terminator.LF, null, () -> false);
        DocumentSaver.commit(tmp, out);
        // edited lines use the default separator (LF here)
        byte[] expectedBody = "eins\nzwei!\ndrei".getBytes(StandardCharsets.UTF_16LE);
        byte[] expected = new byte[expectedBody.length + 2];
        expected[0] = (byte) 0xFF;
        expected[1] = (byte) 0xFE;
        System.arraycopy(expectedBody, 0, expected, 2, expectedBody.length);
        assertArrayEquals(expected, Files.readAllBytes(out));
    }

    @Test
    void isoLatin1() throws IOException {
        Path p = write("l1.txt", "Grüße\nnäh\n", StandardCharsets.ISO_8859_1);
        Doc d = load(p, DocumentEncoding.forFile(p, "ISO-8859-1"));
        assertEquals(List.of("Grüße", "näh", ""), lines(d.content()));
    }

    @Test
    void utf8BomIsPreserved() throws IOException {
        byte[] body = "a\nb".getBytes(StandardCharsets.UTF_8);
        byte[] data = new byte[body.length + 3];
        data[0] = (byte) 0xEF;
        data[1] = (byte) 0xBB;
        data[2] = (byte) 0xBF;
        System.arraycopy(body, 0, data, 3, body.length);
        Path p = write("bom.txt", data);
        Doc d = load(p);
        assertEquals(List.of("a", "b"), lines(d.content()));
        Path out = dir.resolve("bom-out.txt");
        DocumentSaver.commit(DocumentSaver.writeTemp(d.content().snapshot(), out, d.enc(), LineIndex.Terminator.LF, null, () -> false), out);
        assertArrayEquals(data, Files.readAllBytes(out));
    }

    @Test
    void unmodifiedSaveIsByteIdentical() throws IOException {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 5000; i++) {
            sb.append("row ").append(i).append(i % 3 == 0 ? "\r\n" : "\n");
        }
        Path p = write("big.txt", sb.toString(), StandardCharsets.UTF_8);
        Doc d = load(p);
        Path out = dir.resolve("big-out.txt");
        DocumentSaver.commit(DocumentSaver.writeTemp(d.content().snapshot(), out, d.enc(), LineIndex.Terminator.LF, null, () -> false), out);
        assertArrayEquals(Files.readAllBytes(p), Files.readAllBytes(out));
    }

    @Test
    void editsAcrossBlocks() throws IOException {
        StringBuilder sb = new StringBuilder();
        List<String> model = new ArrayList<>();
        for (int i = 0; i < 2000; i++) {
            sb.append("L").append(i).append('\n');
            model.add("L" + i);
        }
        model.add("");
        Path p = write("edit.txt", sb.toString(), StandardCharsets.UTF_8);
        Doc d = load(p);
        FileBackedContent c = d.content();

        // insert text in a line
        c.insertTextSegment(300, 1, "XY", null);
        model.set(300, "LXY300");
        // split a line
        c.insertLineBreak(700, 2);
        model.set(700, "L7");
        model.add(701, "00");
        // remove a multi line range spanning two blocks: from line 250 offset 2 to line 520 offset 1
        c.removeRange(TextPos.ofLeading(250, 2), TextPos.ofLeading(520, 1));
        String merged = model.get(250).substring(0, 2) + model.get(520).substring(1);
        for (int i = 520; i > 250; i--) {
            model.remove(i);
        }
        model.set(250, merged);
        // append at the end
        c.insertTextSegment(c.size() - 1, 0, "tail", null);
        model.set(model.size() - 1, "tail");

        assertEquals(model, lines(c));
        assertTrue(c.pieceCount() < 20);

        Path out = dir.resolve("edit-out.txt");
        DocumentSaver.commit(DocumentSaver.writeTemp(c.snapshot(), out, d.enc(), LineIndex.Terminator.LF, null, () -> false), out);
        assertEquals(String.join("\n", model), Files.readString(out));

        // the snapshot scan sees the same lines
        List<String> scanned = new ArrayList<>();
        assertTrue(c.snapshot().scan((i, t, cont) -> scanned.add(t), () -> false));
        assertEquals(model, scanned);
    }

    @Test
    void removeEverything() throws IOException {
        Doc d = load(write("all.txt", "a\nb\nc", StandardCharsets.UTF_8));
        FileBackedContent c = d.content();
        c.removeRange(TextPos.ZERO, TextPos.ofLeading(2, 1));
        assertEquals(List.of(""), lines(c));
    }

    @Test
    void newDocument() throws IOException {
        FileBackedContent c = new FileBackedContent();
        c.insertTextSegment(0, 0, "hello", null);
        c.insertLineBreak(0, 5);
        c.insertTextSegment(1, 0, "world", null);
        assertEquals(List.of("hello", "world"), lines(c));
        Path out = dir.resolve("new.txt");
        DocumentSaver.commit(DocumentSaver.writeTemp(c.snapshot(), out, new DocumentEncoding(StandardCharsets.UTF_8, 0),
                LineIndex.Terminator.CRLF, null, () -> false), out);
        assertEquals("hello\r\nworld", Files.readString(out));
    }

    @Test
    void progressiveIndexGrows() throws IOException {
        // more than one 4 MB scan buffer
        StringBuilder sb = new StringBuilder();
        String line = "x".repeat(99);
        int n = 60_000;
        for (int i = 0; i < n; i++) {
            sb.append(line).append('\n');
        }
        Path p = write("prog.txt", sb.toString(), StandardCharsets.US_ASCII);
        DocumentEncoding enc = DocumentEncoding.detect(p);
        LineIndex idx = new LineIndex(p, enc);
        List<LineIndex.Snapshot> snaps = new ArrayList<>();
        idx.build((s, done, total) -> snaps.add(s), () -> false);
        assertTrue(snaps.size() >= 2);
        LineIndex.Snapshot first = snaps.get(0);
        assertFalse(first.finished());
        OriginalFile of = new OriginalFile(p, enc);
        FileBackedContent c = new FileBackedContent(of, first);
        assertFalse(c.isWritable());
        assertEquals(line, c.getText(first.lineCount() - 1));
        int added = c.updateIndex(idx.snapshot());
        assertEquals(n + 1, c.size());
        assertEquals(n + 1 - first.lineCount(), added);
        assertTrue(c.isWritable());
        assertEquals(line, c.getText(n - 1));
        assertEquals("", c.getText(n));
    }
}
