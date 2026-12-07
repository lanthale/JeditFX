package at.itarchitects.jeditfx.doc;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;

/**
 * Element of the line piece table: either a range of unmodified display
 * lines of the original file or a list of edited lines held in memory.
 */
sealed interface Piece permits Piece.Original, Piece.Edited {

    int count();

    /** Range of display lines [start, start+count) of the original file. */
    record Original(int start, int count) implements Piece {

    }

    /**
     * Lines that were created or modified in the editor. continued.get(i)
     * means line i ends with a soft break (no line terminator in the file).
     */
    final class Edited implements Piece {

        final ArrayList<String> lines;
        final BitSet continued;

        Edited(List<String> lines) {
            this(lines, new BitSet());
        }

        Edited(List<String> lines, BitSet continued) {
            this.lines = new ArrayList<>(lines);
            this.continued = (BitSet) continued.clone();
        }

        @Override
        public int count() {
            return lines.size();
        }

        Edited copy() {
            return new Edited(lines, continued);
        }

        Edited slice(int from, int to) {
            return new Edited(lines.subList(from, to), continued.get(from, to));
        }

        void append(Edited other) {
            int n = lines.size();
            lines.addAll(other.lines);
            for (int i = other.continued.nextSetBit(0); i >= 0; i = other.continued.nextSetBit(i + 1)) {
                continued.set(n + i);
            }
        }
    }
}
