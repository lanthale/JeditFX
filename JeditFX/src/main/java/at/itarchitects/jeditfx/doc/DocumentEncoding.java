package at.itarchitects.jeditfx.doc;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;

/**
 * Charset of a document plus the byte level information needed to scan it for
 * line breaks without decoding it: the length of a byte order mark and the
 * encoded form of CR and LF.
 */
public final class DocumentEncoding {

    private final Charset charset;
    private final int bomLength;
    private final byte[] lf;
    private final byte[] cr;

    public DocumentEncoding(Charset charset, int bomLength) {
        this.charset = charset;
        this.bomLength = bomLength;
        this.lf = "\n".getBytes(charset);
        this.cr = "\r".getBytes(charset);
        if (lf.length != cr.length) {
            throw new IllegalArgumentException("Unsupported charset " + charset);
        }
    }

    /**
     * Creates the encoding for a file. The detected charset name (may be null)
     * is normalized: a BOM decides the byte order of UTF-16/32, generic
     * "UTF-16" names are replaced by explicit LE/BE charsets so that encoding
     * single lines never emits a BOM.
     */
    public static DocumentEncoding forFile(Path file, String detected) throws IOException {
        byte[] head = new byte[4];
        int n;
        try (FileChannel ch = FileChannel.open(file, StandardOpenOption.READ)) {
            ByteBuffer bb = ByteBuffer.wrap(head);
            n = Math.max(0, ch.read(bb));
        }
        byte[] h = Arrays.copyOf(head, n);
        if (startsWith(h, 0x00, 0x00, 0xFE, 0xFF)) {
            return new DocumentEncoding(Charset.forName("UTF-32BE"), 4);
        }
        if (startsWith(h, 0xFF, 0xFE, 0x00, 0x00)) {
            return new DocumentEncoding(Charset.forName("UTF-32LE"), 4);
        }
        if (startsWith(h, 0xEF, 0xBB, 0xBF)) {
            return new DocumentEncoding(StandardCharsets.UTF_8, 3);
        }
        if (startsWith(h, 0xFE, 0xFF)) {
            return new DocumentEncoding(StandardCharsets.UTF_16BE, 2);
        }
        if (startsWith(h, 0xFF, 0xFE)) {
            return new DocumentEncoding(StandardCharsets.UTF_16LE, 2);
        }
        Charset cs = StandardCharsets.ISO_8859_1;
        if (detected != null) {
            try {
                cs = Charset.forName(detected);
            } catch (IllegalArgumentException ex) {
                // keep fallback
            }
        }
        if (cs.name().equals("UTF-16")) {
            cs = StandardCharsets.UTF_16BE;
        } else if (cs.name().equals("UTF-32")) {
            cs = Charset.forName("UTF-32BE");
        }
        try {
            return new DocumentEncoding(cs, 0);
        } catch (IllegalArgumentException | UnsupportedOperationException ex) {
            return new DocumentEncoding(StandardCharsets.ISO_8859_1, 0);
        }
    }

    /**
     * Detects the encoding of a file from its first few megabytes (reading
     * the whole file would take far too long for huge files). Pure ASCII and
     * valid UTF-8 samples are treated as UTF-8.
     */
    public static DocumentEncoding detect(Path file) throws IOException {
        final int sampleSize = 4 * 1024 * 1024;
        byte[] sample;
        try (FileChannel ch = FileChannel.open(file, StandardOpenOption.READ)) {
            ByteBuffer bb = ByteBuffer.allocate((int) Math.min(sampleSize, ch.size()));
            while (bb.hasRemaining() && ch.read(bb) > 0) {
                // fill
            }
            sample = Arrays.copyOf(bb.array(), bb.position());
        }
        org.mozilla.universalchardet.UniversalDetector det = new org.mozilla.universalchardet.UniversalDetector();
        det.handleData(sample, 0, sample.length);
        det.dataEnd();
        String detected = det.getDetectedCharset();
        if (detected == null || detected.equals("US-ASCII")) {
            detected = isValidUtf8(sample) ? "UTF-8" : "ISO-8859-1";
        }
        return forFile(file, detected);
    }

    private static boolean isValidUtf8(byte[] sample) {
        // ignore a multi byte sequence cut off at the end of the sample
        int len = sample.length;
        int back = 0;
        while (back < 3 && len - back - 1 >= 0 && (sample[len - back - 1] & 0xC0) == 0x80) {
            back++;
        }
        if (len - back - 1 >= 0 && (sample[len - back - 1] & 0xC0) == 0xC0) {
            len = len - back - 1;
        }
        try {
            StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(sample, 0, len));
            return true;
        } catch (java.nio.charset.CharacterCodingException ex) {
            return false;
        }
    }

    private static boolean startsWith(byte[] h, int... prefix) {
        if (h.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if ((h[i] & 0xFF) != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    public Charset charset() {
        return charset;
    }

    /** Number of BOM bytes at the start of the file. */
    public int bomLength() {
        return bomLength;
    }

    /** Width of one code unit used for line break scanning (1, 2 or 4 bytes). */
    public int unitWidth() {
        return lf.length;
    }

    /** The LF byte of an encoding with unit width 1. */
    byte lfByte() {
        return lf[0];
    }

    /** The CR byte of an encoding with unit width 1. */
    byte crByte() {
        return cr[0];
    }

    public boolean isLF(byte[] buf, int pos) {
        return matches(buf, pos, lf);
    }

    public boolean isCR(byte[] buf, int pos) {
        return matches(buf, pos, cr);
    }

    private static boolean matches(byte[] buf, int pos, byte[] unit) {
        for (int i = 0; i < unit.length; i++) {
            if (buf[pos + i] != unit[i]) {
                return false;
            }
        }
        return true;
    }

    /** How a long line may be split without breaking a character. */
    private enum BreakMode {
        ANY, UTF8, UTF16LE, UTF16BE, LOW_BYTE, NEVER
    }

    private BreakMode breakMode;

    private BreakMode breakMode() {
        if (breakMode == null) {
            String n = charset.name().toUpperCase(java.util.Locale.ROOT);
            if (n.startsWith("ISO-2022") || n.startsWith("UTF-7") || n.startsWith("HZ") || n.contains("JIS_X0212")) {
                breakMode = BreakMode.NEVER; // stateful encodings
            } else if (n.equals("UTF-8")) {
                breakMode = BreakMode.UTF8;
            } else if (lf.length == 2) {
                breakMode = lf[0] == 0 ? BreakMode.UTF16BE : BreakMode.UTF16LE;
            } else if (lf.length == 4) {
                breakMode = BreakMode.ANY;
            } else {
                float max;
                try {
                    max = charset.newEncoder().maxBytesPerChar();
                } catch (UnsupportedOperationException ex) {
                    max = 4;
                }
                breakMode = max <= 1.0f ? BreakMode.ANY : BreakMode.LOW_BYTE;
            }
        }
        return breakMode;
    }

    /** True if long lines of this encoding can be split into segments. */
    public boolean canSoftBreak() {
        return breakMode() != BreakMode.NEVER;
    }

    /**
     * True if a line may be split right before the code unit at pos without
     * cutting a character in two.
     */
    public boolean isSafeBreak(byte[] buf, int pos) {
        switch (breakMode()) {
            case ANY:
                return true;
            case UTF8:
                return (buf[pos] & 0xC0) != 0x80;
            case UTF16LE: {
                int hi = buf[pos + 1] & 0xFF;
                return hi < 0xDC || hi > 0xDF;
            }
            case UTF16BE: {
                int hi = buf[pos] & 0xFF;
                return hi < 0xDC || hi > 0xDF;
            }
            case LOW_BYTE:
                // bytes below 0x40 are never trail bytes in Shift_JIS, GBK, Big5, EUC-*
                return (buf[pos] & 0xFF) < 0x40;
            default:
                return false;
        }
    }

    /** Display name, e.g. for the status bar. */
    public String displayName() {
        return bomLength > 0 ? charset.name() + " (BOM)" : charset.name();
    }
}
