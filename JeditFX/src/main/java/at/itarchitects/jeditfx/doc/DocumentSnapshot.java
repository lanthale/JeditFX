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

    private final OriginalFile original;
    private final LineIndex.Snapshot index;
    private final List<Piece> pieces;
    private final int lineCount;

    DocumentSnapshot(OriginalFile original, LineIndex.Snapshot index, List<Piece> pieces, int lineCount) {
        this.original = original;
        this.index = index;
        this.pieces = pieces;
        this.lineCount = lineCount;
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
                boolean ok = original.scanLines(index, o.start(), o.count(), (text, cont) -> {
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
}
