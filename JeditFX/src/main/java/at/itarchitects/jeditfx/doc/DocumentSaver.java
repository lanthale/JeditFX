package at.itarchitects.jeditfx.doc;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CodingErrorAction;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.function.BooleanSupplier;

/**
 * Writes a {@link DocumentSnapshot} to disk. Unmodified line ranges are copied
 * byte by byte from the original file (keeping their original line
 * terminators), edited lines are encoded with the document charset.
 * <p>
 * The data is written to a temporary file next to the target first; it is
 * moved over the target with {@link #commit(Path, Path)} after the original
 * file has been closed.
 */
public final class DocumentSaver {

    /** Progress callback: work done / total work (in lines). */
    @FunctionalInterface
    public interface Progress {

        void update(long done, long total);
    }

    private DocumentSaver() {
    }

    /**
     * Writes the snapshot into a temporary file in the target directory.
     *
     * @return the temporary file, or null if cancelled
     */
    public static Path writeTemp(DocumentSnapshot snap, Path target, DocumentEncoding encoding,
            LineIndex.Terminator separator, Progress progress, BooleanSupplier cancelled) throws IOException {
        Path dir = target.toAbsolutePath().getParent();
        Path tmp = Files.createTempFile(dir, "." + target.getFileName() + ".", ".jeditfx-tmp");
        boolean ok = false;
        try (FileChannel out = FileChannel.open(tmp, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
            CharsetEncoder enc = encoding.charset().newEncoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            byte[] sep = encode(enc, separator.text());
            OriginalFile orig = snap.original();
            LineIndex.Snapshot idx = snap.index();

            if (encoding.bomLength() > 0) {
                if (orig != null) {
                    orig.copyRaw(0, encoding.bomLength(), out);
                } else {
                    writeAll(out, encode(enc, "﻿"));
                }
            }
            long total = Math.max(1, snap.lineCount());
            long done = 0;
            boolean first = true;
            boolean prevContinued = false; // last written line ends with a soft break
            int originalLines = idx == null ? 0 : idx.lineCount();
            for (Piece p : snap.pieces()) {
                if (cancelled.getAsBoolean()) {
                    return null;
                }
                if (p.count() == 0) {
                    continue;
                }
                if (!first && !prevContinued) {
                    writeAll(out, sep);
                }
                first = false;
                if (p instanceof Piece.Original o) {
                    long from = orig.lineStart(idx, o.start());
                    int next = o.start() + o.count();
                    long nextStart = next < originalLines ? orig.lineStart(idx, next) : -1;
                    long to = orig.contentEnd(nextStart);
                    orig.copyRaw(from, to, out);
                    // soft break: there are no terminator bytes between the lines
                    prevContinued = nextStart >= 0 && to == nextStart;
                } else {
                    Piece.Edited e = (Piece.Edited) p;
                    for (int i = 0; i < e.lines.size(); i++) {
                        if (i > 0 && !e.continued.get(i - 1)) {
                            writeAll(out, sep);
                        }
                        try {
                            writeAll(out, encode(enc, e.lines.get(i)));
                        } catch (CharacterCodingException ex) {
                            throw new IOException("The text contains characters that cannot be stored in "
                                    + encoding.charset().name(), ex);
                        }
                    }
                    prevContinued = e.continued.get(e.lines.size() - 1);
                }
                done += p.count();
                if (progress != null) {
                    progress.update(done, total);
                }
            }
            out.force(false);
            ok = true;
            return tmp;
        } finally {
            if (!ok) {
                Files.deleteIfExists(tmp);
            }
        }
    }

    /** Moves the written temporary file over the target. */
    public static void commit(Path tmp, Path target) throws IOException {
        // temp files are created owner-only: keep the permissions of the target
        try {
            if (Files.exists(target)) {
                Files.setPosixFilePermissions(tmp, Files.getPosixFilePermissions(target));
            } else {
                Files.setPosixFilePermissions(tmp, java.nio.file.attribute.PosixFilePermissions.fromString("rw-r--r--"));
            }
        } catch (UnsupportedOperationException ex) {
            // not a POSIX file system
        }
        try {
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static byte[] encode(CharsetEncoder enc, String s) throws CharacterCodingException {
        enc.reset();
        ByteBuffer bb = enc.encode(CharBuffer.wrap(s));
        byte[] b = new byte[bb.remaining()];
        bb.get(b);
        return b;
    }

    private static void writeAll(FileChannel out, byte[] data) throws IOException {
        ByteBuffer bb = ByteBuffer.wrap(data);
        while (bb.hasRemaining()) {
            out.write(bb);
        }
    }
}
