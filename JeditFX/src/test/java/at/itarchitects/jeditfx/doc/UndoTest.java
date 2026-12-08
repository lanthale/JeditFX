package at.itarchitects.jeditfx.doc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import jfx.incubator.scene.control.richtext.TextPos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class UndoTest {

    @TempDir
    Path dir;

    private LargeFileModel load(String text) throws IOException {
        Path p = dir.resolve("u.txt");
        Files.writeString(p, text, StandardCharsets.UTF_8);
        DocumentEncoding enc = new DocumentEncoding(StandardCharsets.UTF_8, 0);
        LineIndex idx = new LineIndex(p, enc);
        assertTrue(idx.build(null, () -> false));
        return new LargeFileModel(new FileBackedContent(new OriginalFile(p, enc), idx.snapshot()));
    }

    private static String text(LargeFileModel m) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < m.size(); i++) {
            sb.append(i > 0 ? "\n" : "").append(m.getPlainText(i));
        }
        return sb.toString();
    }

    @Test
    void undoRedoRestoresText() throws IOException {
        LargeFileModel m = load("one\ntwo\nthree");
        FileBackedContent c = m.content();
        assertTrue(c.isUnmodified());
        m.replace(null, TextPos.ofLeading(1, 0), TextPos.ofLeading(1, 3), "2\nzwei");
        m.replace(null, TextPos.ofLeading(0, 3), TextPos.ofLeading(0, 3), "!");
        assertEquals("one!\n2\nzwei\nthree", text(m));
        assertFalse(c.isUnmodified());
        assertTrue(m.isUndoable());
        m.undo(null);
        assertEquals("one\n2\nzwei\nthree", text(m));
        m.undo(null);
        assertEquals("one\ntwo\nthree", text(m));
        // back at the state of the file: not modified any more
        assertTrue(c.isUnmodified());
        assertFalse(m.isUndoable());
        m.redo(null);
        assertEquals("one\n2\nzwei\nthree", text(m));
        assertFalse(c.isUnmodified());
        m.undo(null);
        assertTrue(c.isUnmodified());
    }

    @Test
    void emptyDocumentIsUnmodifiedWhenEmptyAgain() {
        LargeFileModel m = new LargeFileModel(new FileBackedContent());
        assertTrue(m.content().isUnmodified());
        m.replace(null, TextPos.ZERO, TextPos.ZERO, "abc\nd");
        assertFalse(m.content().isUnmodified());
        m.undo(null);
        assertEquals("", text(m));
        assertTrue(m.content().isUnmodified());
    }
}
