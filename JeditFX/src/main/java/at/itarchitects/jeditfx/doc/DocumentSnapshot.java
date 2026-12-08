package at.itarchitects.jeditfx.doc;

import java.io.IOException;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * Immutable state of a document (piece table + index snapshot) that can be
 * read from a background thread while the editor continues to work.
 */
public final class DocumentSnapshot {

    /** Receives the lines of the document in order. */
    @FunctionalInterface
    public interface LineVisitor {

        /**
         * @param continued true if the line ends with a soft break, i.e. the
         * physical line continues in the next display line
         */
        void visit(int line, String text, boolean continued);
    }

    /** Receives the lines of the document in order, with their line terminators. */
    @FunctionalInterface
    public interface TextVisitor {

        /**
         * @param terminator the line terminator as it is written by
         * {@link DocumentSaver}: "\n", "\r\n" or "\r"; "" for a soft break
         * and for the last line of the document
         */
        void visit(int line, String text, String terminator);
    }

    private final OriginalFile original;
    private final LineIndex.Snapshot index;
    private final List<Piece> pieces;
    private final int lineCount;
    private final LineIndex.Terminator separator;

    DocumentSnapshot(OriginalFile original, LineIndex.Snapshot index, List<Piece> pieces, int lineCount,
            LineIndex.Terminator separator) {
        this.separator = separator;
        this.original = original;
        this.index = index;
        this.pieces = pieces;
        this.lineCount = lineCount;
    }

    /** Line separator for edited lines (see {@link FileBackedContent#separator()}). */
    public LineIndex.Terminator separator() {
        return separator;
    }

    public int lineCount() {
        return lineCount;
    }

    OriginalFile original() {
        return original;
    }

    LineIndex.Snapshot index() {
        return index;
    }

    List<Piece> pieces() {
        return pieces;
    }

    /**
     * Visits all lines sequentially.
     *
     * @return false if cancelled
     */
    public boolean scan(LineVisitor visitor, BooleanSupplier cancelled) throws IOException {
        int[] line = {0};
        for (Piece p : pieces) {
            if (p instanceof Piece.Original o) {
                int[] n = {0};
                boolean ok = original.scanLines(index, o.start(), o.count(), (text, cont, term) -> {
                    visitor.visit(line[0]++, text, cont);
                    n[0]++;
                }, cancelled);
                if (!ok) {
                    return false;
                }
                // defensive: keep line numbers in sync if the file ended early
                while (n[0]++ < o.count()) {
                    visitor.visit(line[0]++, "", false);
                }
            } else {
                Piece.Edited e = (Piece.Edited) p;
                for (int i = 0; i < e.lines.size(); i++) {
                    if ((i & 0x3FF) == 0 && cancelled.getAsBoolean()) {
                        return false;
                    }
                    visitor.visit(line[0]++, e.lines.get(i), e.continued.get(i));
                }
            }
        }
        return true;
    }

    /**
     * Visits all lines sequentially with their line terminators, i.e. the
     * concatenation of all text and terminators is the text of the saved
     * file. Like {@link DocumentSaver}, unmodified lines keep the terminator
     * of the file, while edited lines and the last line of every piece use
     * the separator.
     *
     * @return false if cancelled
     */
    public boolean scanText(TextVisitor visitor, BooleanSupplier cancelled) throws IOException {
        final String sep = separator.text();
        // a line is passed on when the next one is known: the last line of the
        // document has no terminator
        final int[] line = {0};
        final String[] pending = {null};
        final String[] pendingTerm = {null};
        java.util.function.BiConsumer<String, String> emit = (text, term) -> {
            if (pending[0] != null) {
                visitor.visit(line[0]++, pending[0], pendingTerm[0]);
            }
            pending[0] = text;
            pendingTerm[0] = term;
        };
        for (Piece p : pieces) {
            if (p.count() == 0) {
                continue;
            }
            if (p instanceof Piece.Original o) {
                int[] n = {0};
                boolean ok = original.scanLines(index, o.start(), o.count(), (text, cont, term) -> {
                    boolean last = ++n[0] == o.count();
                    emit.accept(text, cont ? "" : (last ? sep : term));
                }, cancelled);
                if (!ok) {
                    return false;
                }
                while (n[0]++ < o.count()) {
                    emit.accept("", sep);
                }
            } else {
                Piece.Edited e = (Piece.Edited) p;
                for (int i = 0; i < e.lines.size(); i++) {
                    if ((i & 0x3FF) == 0 && cancelled.getAsBoolean()) {
                        return false;
                    }
                    emit.accept(e.lines.get(i), e.continued.get(i) ? "" : sep);
                }
            }
        }
        if (pending[0] != null) {
            visitor.visit(line[0], pending[0], "");
        }
        return true;
    }
}
