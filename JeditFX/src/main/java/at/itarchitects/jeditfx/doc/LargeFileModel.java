package at.itarchitects.jeditfx.doc;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import jfx.incubator.scene.control.richtext.StyleResolver;
import jfx.incubator.scene.control.richtext.TextPos;
import jfx.incubator.scene.control.richtext.model.CodeTextModel;
import jfx.incubator.scene.control.richtext.model.DataFormatHandler;
import jfx.incubator.scene.control.richtext.model.PlainTextFormatHandler;
import jfx.incubator.scene.control.richtext.model.StyleAttributeMap;
import jfx.incubator.scene.control.richtext.model.StyledInput;
import jfx.incubator.scene.control.richtext.model.StyledTextModel;
import javafx.scene.input.DataFormat;

/**
 * Code text model backed by a {@link FileBackedContent}. Supports growing the
 * document while the file is being indexed, and copies text without line
 * breaks at soft breaks.
 */
public final class LargeFileModel extends CodeTextModel {

    /** Largest selection (in characters) that can be copied. */
    public static final long MAX_COPY_CHARS = 256L * 1024 * 1024;

    private final FileBackedContent content;

    public LargeFileModel(FileBackedContent content) {
        super(content);
        this.content = content;
        registerDataFormatHandler(new SoftBreakPlainTextHandler(), true, true, 0);
    }

    public FileBackedContent content() {
        return content;
    }

    /** True if the display line ends with a soft break. */
    public boolean isContinued(int line) {
        return content.isContinued(line);
    }

    /**
     * Applies a newer index snapshot and notifies the views about the
     * appended lines. Must be called on the FX application thread.
     */
    public void applyIndex(LineIndex.Snapshot snapshot) {
        int oldSize = content.size();
        TextPos oldEnd = oldSize == 0 ? TextPos.ZERO : getDocumentEnd();
        int added = content.updateIndex(snapshot);
        if (added > 0) {
            if (oldSize == 0) {
                TextPos end = getDocumentEnd();
                fireChangeEvent(TextPos.ZERO, TextPos.ZERO, 0, added - 1, end.offset());
            } else {
                int lastLen = getParagraphLength(content.size() - 1);
                fireChangeEvent(oldEnd, oldEnd, 0, added, lastLen);
            }
        }
    }

    /**
     * Text of the range; line endings only at real line breaks.
     */
    public String getText(TextPos start, TextPos end, String lineEnding) throws IOException {
        if (end.compareTo(start) < 0) {
            TextPos t = start;
            start = end;
            end = t;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = start.index(); i <= end.index(); i++) {
            String s = getPlainText(i);
            int from = i == start.index() ? Math.min(start.offset(), s.length()) : 0;
            int to = i == end.index() ? Math.min(end.offset(), s.length()) : s.length();
            if (to > from) {
                sb.append(s, from, to);
            }
            if (i < end.index() && !content.isContinued(i)) {
                sb.append(lineEnding);
            }
            if (sb.length() > MAX_COPY_CHARS) {
                throw new IOException("The selection is too large to copy (more than "
                        + MAX_COPY_CHARS / (1024 * 1024) + " M characters)");
            }
        }
        return sb.toString();
    }

    /** Plain text clipboard handler that ignores soft breaks. */
    private static final class SoftBreakPlainTextHandler extends DataFormatHandler {

        SoftBreakPlainTextHandler() {
            super(DataFormat.PLAIN_TEXT);
        }

        @Override
        public StyledInput createStyledInput(Object src, StyleAttributeMap attrs) throws IOException {
            return PlainTextFormatHandler.getInstance().createStyledInput(src, attrs);
        }

        @Override
        public Object copy(StyledTextModel m, StyleResolver resolver, TextPos start, TextPos end) throws IOException {
            if (m instanceof LargeFileModel lm) {
                return lm.getText(start, end, m.getLineEnding().getText());
            }
            return PlainTextFormatHandler.getInstance().copy(m, resolver, start, end);
        }

        @Override
        public void save(StyledTextModel m, StyleResolver resolver, TextPos start, TextPos end, OutputStream out)
                throws IOException {
            out.write(((String) copy(m, resolver, start, end)).getBytes(StandardCharsets.UTF_8));
        }
    }
}
