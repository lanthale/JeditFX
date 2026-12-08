package at.itarchitects.jeditfx.doc;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import jfx.incubator.scene.control.richtext.TextPos;
import jfx.incubator.scene.control.richtext.model.BasicTextModel;
import jfx.incubator.scene.control.richtext.model.StyleAttributeMap;

/**
 * Text content for the RichTextArea that keeps the file on disk.
 * <p>
 * Display lines of the original file are read on demand in blocks of
 * {@link LineIndex#BLOCK} lines and kept in a small LRU cache. Edits are
 * stored in a line based piece table, so memory usage depends only on the
 * amount of edited text, not on the file size.
 * <p>
 * Very long physical lines are split into several display lines by soft
 * breaks; {@link #isContinued(int)} tells whether a display line ends with
 * such a soft break.
 * <p>
 * Not thread safe: to be used from the FX application thread. Background work
 * (search, save) uses a {@link DocumentSnapshot}.
 */
public final class FileBackedContent implements BasicTextModel.Content {

    private static final long CACHE_CHARS = 32L * 1024 * 1024;

    private final OriginalFile original;
    private LineIndex.Snapshot index;
    private final ArrayList<Piece> pieces = new ArrayList<>();
    private int[] prefix = new int[]{0};
    private int[] continuedPrefix; // lazily computed, null = invalid
    private boolean writable;
    private long modCount;

    private final LinkedHashMap<Integer, OriginalFile.Block> cache = new LinkedHashMap<>(64, 0.75f, true);
    private long cachedChars;
    // the last, still growing block while indexing
    private int tailBlock = -1;
    private long tailBlockEnd = -1;
    private OriginalFile.Block tailLines;

    /** Creates an empty, writable document without a file. */
    public FileBackedContent() {
        this.original = null;
        this.index = null;
        pieces.add(new Piece.Edited(List.of("")));
        rebuildPrefix();
        writable = true;
    }

    /** Creates a document for the (possibly still indexing) file. */
    public FileBackedContent(OriginalFile original, LineIndex.Snapshot index) {
        this.original = original;
        this.index = index;
        int n = Math.max(index.lineCount(), 0);
        if (n > 0) {
            pieces.add(new Piece.Original(0, n));
        } else if (index.finished()) {
            pieces.add(new Piece.Edited(List.of("")));
        }
        rebuildPrefix();
        writable = index.finished();
    }

    public OriginalFile original() {
        return original;
    }

    public LineIndex.Snapshot indexSnapshot() {
        return index;
    }

    /** Incremented on every edit. */
    public long modCount() {
        return modCount;
    }

    /**
     * Applies a newer index snapshot while the file is still being indexed.
     *
     * @return number of lines appended
     */
    public int updateIndex(LineIndex.Snapshot s) {
        if (original == null || (index != null && index.done())) {
            return 0;
        }
        int oldCount = size();
        this.index = s;
        int n = s.lineCount();
        pieces.clear();
        if (n > 0) {
            pieces.add(new Piece.Original(0, n));
        }
        rebuildPrefix();
        if (s.finished()) {
            writable = true;
        }
        tailBlock = -1;
        tailLines = null;
        return size() - oldCount;
    }

    public boolean isIndexing() {
        return original != null && !index.done();
    }

    /**
     * True if the file has more lines than the editor can address: only the
     * first part is shown and the document cannot be edited or saved.
     */
    public boolean isTruncated() {
        return original != null && index.truncated();
    }

    // ------------------------------------------------------------------ read
    @Override
    public int size() {
        return prefix[prefix.length - 1];
    }

    @Override
    public String getText(int line) {
        if (line < 0 || line >= size()) {
            return "";
        }
        int p = pieceAt(line);
        int local = line - prefix[p];
        Piece piece = pieces.get(p);
        if (piece instanceof Piece.Original o) {
            int k = o.start() + local;
            OriginalFile.Block b = block(k / LineIndex.BLOCK);
            int i = k % LineIndex.BLOCK;
            return i < b.lines().size() ? b.lines().get(i) : "";
        }
        return ((Piece.Edited) piece).lines.get(local);
    }

    /** True if the display line ends with a soft break (continues in the next line). */
    public boolean isContinued(int line) {
        if (line < 0 || line >= size()) {
            return false;
        }
        int p = pieceAt(line);
        int local = line - prefix[p];
        Piece piece = pieces.get(p);
        if (piece instanceof Piece.Original o) {
            return originalContinued(o.start() + local);
        }
        return ((Piece.Edited) piece).continued.get(local);
    }

    private boolean originalContinued(int k) {
        return block(k / LineIndex.BLOCK).continued().get(k % LineIndex.BLOCK);
    }

    /** Number of continued lines among original lines [0, k). */
    private int originalContinuedBefore(int k) {
        if (k >= index.lineCount()) {
            return index.virtualBreaks();
        }
        int block = k / LineIndex.BLOCK;
        int within = k % LineIndex.BLOCK;
        int c = index.virtualBefore(block);
        if (within > 0) {
            c += block(block).continued().get(0, within).cardinality();
        }
        return c;
    }

    /**
     * Line separator used for edited lines when saving: the first line
     * terminator of the file, or the one of the platform.
     */
    public LineIndex.Terminator separator() {
        if (index != null && index.terminator() != null) {
            return index.terminator();
        }
        return System.lineSeparator().equals("\r\n") ? LineIndex.Terminator.CRLF : LineIndex.Terminator.LF;
    }

    /**
     * Line terminator of a display line as it is written when saving (see
     * {@link DocumentSnapshot#scanText}): "" for a soft break and for the
     * last line.
     */
    public String terminator(int line) {
        if (line < 0 || line >= size() - 1 || isContinued(line)) {
            return "";
        }
        int p = pieceAt(line);
        int local = line - prefix[p];
        Piece piece = pieces.get(p);
        if (piece instanceof Piece.Original o && local < o.count() - 1) {
            int k = o.start() + local;
            return block(k / LineIndex.BLOCK).terminator(k % LineIndex.BLOCK);
        }
        return separator().text();
    }

    /** 0-based physical (real) line number of a display line. */
    public int physicalLine(int line) {
        if (line <= 0) {
            return 0;
        }
        line = Math.min(line, size());
        int[] cp = continuedPrefix();
        int p = line >= size() ? pieces.size() - 1 : pieceAt(line);
        int local = line - prefix[p];
        int before = cp[p];
        Piece piece = pieces.get(p);
        if (piece instanceof Piece.Original o) {
            before += originalContinuedBefore(o.start() + local) - originalContinuedBefore(o.start());
        } else {
            before += ((Piece.Edited) piece).continued.get(0, local).cardinality();
        }
        return line - before;
    }

    /** Number of physical lines. */
    public int physicalLineCount() {
        int[] cp = continuedPrefix();
        return size() - cp[pieces.size()];
    }

    private int[] continuedPrefix() {
        if (continuedPrefix == null) {
            int[] cp = new int[pieces.size() + 1];
            int sum = 0;
            for (int i = 0; i < pieces.size(); i++) {
                cp[i] = sum;
                Piece p = pieces.get(i);
                if (p instanceof Piece.Original o) {
                    sum += originalContinuedBefore(o.start() + o.count()) - originalContinuedBefore(o.start());
                } else {
                    sum += ((Piece.Edited) p).continued.cardinality();
                }
            }
            cp[pieces.size()] = sum;
            continuedPrefix = cp;
        }
        return continuedPrefix;
    }

    private OriginalFile.Block block(int block) {
        OriginalFile.Block b = cache.get(block);
        if (b != null) {
            return b;
        }
        if (index.isBlockComplete(block)) {
            b = original.readBlock(index, block);
            cache.put(block, b);
            cachedChars += chars(b.lines());
            evict();
            return b;
        }
        long end = index.blockEnd(block);
        if (tailBlock != block || tailBlockEnd != end || tailLines == null) {
            tailLines = original.readBlock(index, block);
            tailBlock = block;
            tailBlockEnd = end;
        }
        return tailLines;
    }

    private static long chars(List<String> lines) {
        long c = 0;
        for (String s : lines) {
            c += s.length() + 16;
        }
        return c;
    }

    private void evict() {
        var it = cache.entrySet().iterator();
        while (cachedChars > CACHE_CHARS && cache.size() > 4 && it.hasNext()) {
            Map.Entry<Integer, OriginalFile.Block> e = it.next();
            cachedChars -= chars(e.getValue().lines());
            it.remove();
        }
    }

    private int pieceAt(int line) {
        // largest p with prefix[p] <= line, p < pieces.size()
        int lo = 0;
        int hi = pieces.size() - 1;
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (prefix[mid] <= line) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        return lo;
    }

    private void rebuildPrefix() {
        int[] pr = new int[pieces.size() + 1];
        long sum = 0;
        for (int i = 0; i < pieces.size(); i++) {
            pr[i] = (int) sum;
            sum += pieces.get(i).count();
        }
        if (sum > Integer.MAX_VALUE) {
            throw new IllegalStateException("Too many lines");
        }
        pr[pieces.size()] = (int) sum;
        prefix = pr;
        continuedPrefix = null;
    }

    // ----------------------------------------------------------------- write
    @Override
    public boolean isWritable() {
        return writable;
    }

    @Override
    public int insertTextSegment(int line, int offset, String text, StyleAttributeMap attrs) {
        if (line >= size()) {
            insertLines(size(), List.of(text), false);
            return text.length();
        }
        String s = getText(line);
        int off = Math.min(Math.max(offset, 0), s.length());
        setLine(line, s.substring(0, off) + text + s.substring(off));
        return text.length();
    }

    @Override
    public void insertLineBreak(int line, int offset) {
        if (line >= size()) {
            insertLines(size(), List.of(""), false);
            return;
        }
        String s = getText(line);
        boolean cont = isContinued(line);
        int off = Math.min(Math.max(offset, 0), s.length());
        // a real line break: the first part ends with a terminator, the
        // second part keeps the soft break of the original line
        setLine(line, s.substring(0, off), false);
        insertLines(line + 1, List.of(s.substring(off)), cont);
    }

    @Override
    public void removeRange(TextPos start, TextPos end) {
        int ix = start.index();
        String text = getText(ix);
        int so = Math.min(start.offset(), text.length());
        if (ix == end.index()) {
            int eo = Math.min(end.offset(), text.length());
            setLine(ix, text.substring(0, so) + text.substring(eo));
        } else {
            String last = getText(end.index());
            boolean cont = isContinued(end.index());
            int eo = Math.min(end.offset(), last.length());
            setLine(ix, text.substring(0, so) + last.substring(eo), cont);
            removeLines(ix + 1, end.index() - ix);
        }
    }

    /** Replaces the text of one line, keeping its soft break flag. */
    void setLine(int line, String text) {
        setLine(line, text, isContinued(line));
    }

    /** Replaces the text and the soft break flag of one line. */
    void setLine(int line, String text, boolean continued) {
        int p = splitAt(line);
        splitAt(line + 1);
        Piece piece = pieces.get(p);
        if (piece instanceof Piece.Edited e) {
            e.lines.set(0, text);
            e.continued.set(0, continued);
        } else {
            BitSet bs = new BitSet();
            bs.set(0, continued);
            pieces.set(p, new Piece.Edited(List.of(text), bs));
        }
        normalize();
    }

    /** Inserts lines before the given line (line == size() appends). */
    void insertLines(int line, List<String> lines, boolean lastContinued) {
        if (lines.isEmpty()) {
            return;
        }
        int p = splitAt(line);
        BitSet bs = new BitSet();
        bs.set(lines.size() - 1, lastContinued);
        pieces.add(p, new Piece.Edited(lines, bs));
        normalize();
    }

    /** Removes count lines starting at line. */
    void removeLines(int line, int count) {
        if (count <= 0) {
            return;
        }
        int from = splitAt(line);
        int to = splitAt(line + count);
        for (int i = to - 1; i >= from; i--) {
            pieces.remove(i);
        }
        if (pieces.isEmpty()) {
            pieces.add(new Piece.Edited(List.of("")));
        }
        normalize();
    }

    /**
     * Makes sure a piece starts at the given line and returns its index
     * (pieces.size() if line == size()).
     */
    private int splitAt(int line) {
        if (line >= size()) {
            return pieces.size();
        }
        int p = pieceAt(line);
        int local = line - prefix[p];
        if (local == 0) {
            return p;
        }
        Piece piece = pieces.get(p);
        Piece a;
        Piece b;
        if (piece instanceof Piece.Original o) {
            a = new Piece.Original(o.start(), local);
            b = new Piece.Original(o.start() + local, o.count() - local);
        } else {
            Piece.Edited e = (Piece.Edited) piece;
            a = e.slice(0, local);
            b = e.slice(local, e.count());
        }
        pieces.set(p, a);
        pieces.add(p + 1, b);
        rebuildPrefix();
        return p + 1;
    }

    /** Merges adjacent edited pieces and drops empty ones. */
    private void normalize() {
        for (int i = pieces.size() - 1; i >= 0; i--) {
            Piece p = pieces.get(i);
            if (p.count() == 0) {
                pieces.remove(i);
                continue;
            }
            if (i + 1 < pieces.size() && p instanceof Piece.Edited a && pieces.get(i + 1) instanceof Piece.Edited b) {
                a.append(b);
                pieces.remove(i + 1);
            }
        }
        if (pieces.isEmpty()) {
            pieces.add(new Piece.Edited(List.of("")));
        }
        rebuildPrefix();
        modCount++;
    }

    private long unmodifiedCheckedAt = 0;
    private boolean unmodifiedResult = true;

    /**
     * True if the text is the same as the text of the file (or empty for a
     * document without file), e.g. after all edits were undone. Edited lines
     * are compared with the file; documents with many edited lines are
     * reported as modified.
     */
    public boolean isUnmodified() {
        if (modCount != unmodifiedCheckedAt) {
            unmodifiedCheckedAt = modCount;
            unmodifiedResult = compareWithOriginal();
        }
        return unmodifiedResult;
    }

    private static final int MAX_COMPARED_LINES = 10_000;

    private boolean compareWithOriginal() {
        if (original == null) {
            return size() == 1 && getText(0).isEmpty();
        }
        int n = index.lineCount();
        int k = 0; // next line of the file
        int compared = 0;
        for (Piece p : pieces) {
            if (p instanceof Piece.Original o) {
                if (o.start() != k) {
                    return false;
                }
                k += o.count();
            } else {
                Piece.Edited e = (Piece.Edited) p;
                if (k + e.count() > n) {
                    return false;
                }
                compared += e.count();
                if (compared > MAX_COMPARED_LINES) {
                    return false;
                }
                for (int i = 0; i < e.count(); i++, k++) {
                    OriginalFile.Block b = block(k / LineIndex.BLOCK);
                    int j = k % LineIndex.BLOCK;
                    if (j >= b.lines().size() || !b.lines().get(j).equals(e.lines.get(i))
                            || b.continued().get(j) != e.continued.get(i)) {
                        return false;
                    }
                }
            }
        }
        return k == n;
    }

    /** Number of pieces (for tests and diagnostics). */
    int pieceCount() {
        return pieces.size();
    }

    /**
     * Immutable copy of the current state for background tasks.
     */
    public DocumentSnapshot snapshot() {
        List<Piece> copy = new ArrayList<>(pieces.size());
        for (Piece p : pieces) {
            copy.add(p instanceof Piece.Edited e ? e.copy() : p);
        }
        return new DocumentSnapshot(original, index, copy, size(), separator());
    }
}
