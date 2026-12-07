package at.itarchitects.jeditfx.doc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Files with more rows than the editor can address are shown truncated and read-only. */
class TruncatedTest {

    @TempDir
    Path dir;

    private Path file(int lines) throws IOException {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines; i++) {
            sb.append("line ").append(i).append('\n');
        }
        Path p = dir.resolve("many.txt");
        Files.writeString(p, sb.toString(), StandardCharsets.US_ASCII);
        return p;
    }

    @Test
    void stopsAtRowLimit() throws IOException {
        Path p = file(5000);
        DocumentEncoding enc = DocumentEncoding.detect(p);
        LineIndex idx = new LineIndex(p, enc);
        idx.setMaxRows(1000);
        List<LineIndex.Snapshot> snaps = new ArrayList<>();
        assertTrue(idx.build((s, done, total) -> snaps.add(s), () -> false));
        LineIndex.Snapshot s = idx.snapshot();
        assertTrue(s.truncated());
        assertFalse(s.finished());
        assertTrue(s.done());
        assertEquals(1000, s.lineCount());
        assertTrue(snaps.get(snaps.size() - 1).truncated(), "listener gets the final truncated snapshot");

        FileBackedContent c = new FileBackedContent(new OriginalFile(p, enc), s);
        assertTrue(c.isTruncated());
        assertFalse(c.isIndexing());
        assertFalse(c.isWritable());
        assertEquals(1000, c.size());
        assertEquals("line 0", c.getText(0));
        assertEquals("line 999", c.getText(999));
        assertEquals(1000, c.physicalLineCount());

        List<String> scanned = new ArrayList<>();
        assertTrue(c.snapshot().scan((i, t, cont) -> scanned.add(t), () -> false));
        assertEquals(1000, scanned.size());
        assertEquals("line 999", scanned.get(999));
    }

    @Test
    void exactlyAtLimitIsNotTruncated() throws IOException {
        // 1000 terminated lines + empty last line: the limit counts completed lines
        Path p = file(1000);
        LineIndex idx = new LineIndex(p, DocumentEncoding.detect(p));
        idx.setMaxRows(1000);
        idx.build(null, () -> false);
        assertTrue(idx.snapshot().finished());
        assertFalse(idx.snapshot().truncated());
        assertEquals(1001, idx.snapshot().lineCount());
    }
}
