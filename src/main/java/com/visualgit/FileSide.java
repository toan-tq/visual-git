package com.visualgit;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Set;

/**
 * One side of a comparison: where the text came from and how to write it back unchanged.
 *
 * <p>The editor always works on text with "\n" line breaks. This class remembers what the file
 * really used (charset, byte-order mark, CRLF / LF / CR) so that loading and then saving without
 * edits gives back the same bytes, which matters on Windows where CRLF and non-UTF-8 files are
 * common. A side that could not be decoded, or that holds a binary file, is never saved.
 */
final class FileSide {

    /** Bytes inspected for NUL when deciding whether a file is binary (same idea as git). */
    private static final int BINARY_SNIFF = 8000;

    // Where the content lives
    String path;            // file on disk, or null for in-memory content (e.g. a git revision)
    boolean absent;         // path is set but the file does not exist yet: saving creates it
    boolean readOnly;

    // How it is shown
    String displayPath;     // header text, e.g. "src/Foo.java" (falls back to path)
    String badge;           // revision tag shown in the header, e.g. "HEAD", "Working tree"

    // How it is encoded
    Charset charset = StandardCharsets.UTF_8;
    boolean bom;
    boolean guessedCharset; // not valid UTF-8: decoded as ISO-8859-1 so every byte round-trips
    String eol = System.lineSeparator();
    boolean mixedEol;
    boolean binary;
    String loadError;       // non-null: content could not be shown; never save this side

    // Change detection
    String original = "";   // text as loaded / last saved, with "\n" line breaks
    private long stampSize = -1, stampTime = -1;

    String text = "";       // decoded text with "\n" line breaks

    private FileSide() { }

    /** A file on disk; it may not exist yet (then it is empty and saving creates it). */
    static FileSide fromFile(String path, boolean readOnly) {
        FileSide s = new FileSide();
        s.path = path;
        s.readOnly = readOnly;
        s.reload(null);
        return s;
    }

    /** Read-only content held in memory, such as a file at a git revision. */
    static FileSide fromBytes(byte[] bytes, String displayPath, String badge) {
        FileSide s = new FileSide();
        s.readOnly = true;
        s.displayPath = displayPath;
        s.badge = badge;
        s.decode(bytes == null ? new byte[0] : bytes, null);
        s.original = s.text;
        return s;
    }

    /** Read-only text that was already decoded by the caller (the embedded preview). */
    static FileSide fromText(String text, String displayPath, String badge) {
        FileSide s = new FileSide();
        s.readOnly = true;
        s.displayPath = displayPath;
        s.badge = badge;
        String t = text == null ? "" : text;
        if (t.indexOf('\0') >= 0) {
            s.binary = true;
            s.loadError = "Binary file — not shown";
            t = "";
        }
        s.detectEol(t);
        s.text = normalize(t);
        s.original = s.text;
        return s;
    }

    /** Nothing on this side (e.g. a file that is new in a commit). Read-only. */
    static FileSide empty(String displayPath, String badge) {
        return fromText("", displayPath, badge);
    }

    /** A side whose content could not be produced (e.g. git failed). Read-only, never saved. */
    static FileSide failed(String displayPath, String badge, String message) {
        FileSide s = fromText("", displayPath, badge);
        s.loadError = message;
        return s;
    }

    /** Re-read the file, optionally forcing a charset. Clears any edits held in {@link #text}. */
    void reload(Charset forced) {
        loadError = null;
        binary = false;
        if (path == null) return;
        Path p = Paths.get(path);
        if (!Files.exists(p)) {
            absent = true;
            text = "";
            original = "";
            charset = StandardCharsets.UTF_8;
            bom = false;
            eol = System.lineSeparator();
            mixedEol = false;
            stampSize = stampTime = -1;
            return;
        }
        absent = false;
        try {
            if (Files.isDirectory(p)) throw new IOException("is a directory");
            byte[] bytes = Files.readAllBytes(p);
            restamp(p);
            decode(bytes, forced);
        } catch (IOException e) {
            loadError = "Cannot read: " + e.getMessage();
            text = "";
        }
        original = text;
    }

    boolean canSave() {
        return path != null && !readOnly && loadError == null && !binary;
    }

    /** True when the file on disk is no longer the one that was loaded or last saved. */
    boolean changedOnDisk() {
        if (path == null) return false;
        Path p = Paths.get(path);
        if (absent) return Files.exists(p);
        try {
            return Files.size(p) != stampSize || Files.getLastModifiedTime(p).toMillis() != stampTime;
        } catch (IOException e) {
            return true;
        }
    }

    /**
     * Write {@code newText} ("\n" line breaks) back with this side's charset, BOM and line endings.
     * Throws {@link CharacterCodingException} when the text holds characters the charset cannot
     * store, in which case nothing is written.
     */
    void save(String newText) throws IOException {
        if (!canSave()) throw new IOException("this side is read-only");
        byte[] bytes = encode(newText);
        Path p = Paths.get(path);
        if (absent) {
            Path parent = p.toAbsolutePath().getParent();
            if (parent != null) Files.createDirectories(parent);
        }
        Path target = Files.exists(p) ? p.toRealPath() : p.toAbsolutePath();
        writeReplacing(target, bytes);
        absent = false;
        mixedEol = false;
        text = newText;
        original = newText;
        restamp(p);
    }

    byte[] encode(String newText) throws CharacterCodingException {
        String out = "\n".equals(eol) ? newText : newText.replace("\n", eol);
        CharsetEncoder enc = charset.newEncoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);
        ByteBuffer bb = enc.encode(CharBuffer.wrap(out));
        byte[] prefix = bom ? bomBytes(charset) : new byte[0];
        byte[] result = new byte[prefix.length + bb.remaining()];
        System.arraycopy(prefix, 0, result, 0, prefix.length);
        bb.get(result, prefix.length, bb.remaining());
        return result;
    }

    /** "UTF-8 · LF" style summary for the pane header. */
    String formatLabel() {
        if (binary) return "binary";
        String cs = charset.name();
        if (guessedCharset) cs += " (guessed)";
        else if (bom) cs += " BOM";
        String e = mixedEol ? "Mixed" : "\r\n".equals(eol) ? "CRLF" : "\r".equals(eol) ? "CR" : "LF";
        return cs + " · " + e;
    }

    String name() {
        String p = displayPath != null ? displayPath : path;
        if (p == null || p.isEmpty()) return "";
        String norm = p.replace('\\', '/');
        int slash = norm.lastIndexOf('/');
        return slash >= 0 ? norm.substring(slash + 1) : norm;
    }

    String directory() {
        String p = displayPath != null ? displayPath : path;
        if (p == null) return "";
        String norm = p.replace('\\', '/');
        int slash = norm.lastIndexOf('/');
        return slash > 0 ? p.substring(0, slash) : "";
    }

    // ── Decoding ───────────────────────────────────────────────────────────────

    void decode(byte[] b, Charset forced) {
        bom = false;
        guessedCharset = false;
        binary = false;
        int off = 0;
        Charset cs;
        if (startsWith(b, 0xEF, 0xBB, 0xBF)) { cs = StandardCharsets.UTF_8; bom = true; off = 3; }
        else if (startsWith(b, 0xFF, 0xFE)) { cs = StandardCharsets.UTF_16LE; bom = true; off = 2; }
        else if (startsWith(b, 0xFE, 0xFF)) { cs = StandardCharsets.UTF_16BE; bom = true; off = 2; }
        else cs = null;

        if (forced != null) {
            if (cs != null && !cs.equals(forced)) { bom = false; off = 0; }
            cs = forced;
        }
        if (cs == null) {
            if (looksBinary(b)) {
                binary = true;
                loadError = "Binary file — not shown";
                text = "";
                return;
            }
            if (decodes(b, 0, StandardCharsets.UTF_8)) {
                cs = StandardCharsets.UTF_8;
            } else {
                // ISO-8859-1 maps every byte to one char and back, so saving never changes
                // bytes the user did not touch (windows-1252 would turn 5 bytes into U+FFFD).
                cs = StandardCharsets.ISO_8859_1;
                guessedCharset = true;
            }
        }
        charset = cs;
        String s;
        try {
            CharsetDecoder dec = cs.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
            s = dec.decode(ByteBuffer.wrap(b, off, b.length - off)).toString();
        } catch (CharacterCodingException e) {
            loadError = "Not valid " + cs.name() + " — reopen with another encoding";
            text = "";
            return;
        }
        detectEol(s);
        text = normalize(s);
    }

    private void detectEol(String s) {
        int crlf = 0, lf = 0, cr = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\r') {
                if (i + 1 < s.length() && s.charAt(i + 1) == '\n') { crlf++; i++; }
                else cr++;
            } else if (c == '\n') {
                lf++;
            }
        }
        int kinds = (crlf > 0 ? 1 : 0) + (lf > 0 ? 1 : 0) + (cr > 0 ? 1 : 0);
        mixedEol = kinds > 1;
        if (crlf == 0 && lf == 0 && cr == 0) eol = System.lineSeparator();
        else if (crlf >= lf && crlf >= cr) eol = "\r\n";
        else if (lf >= cr) eol = "\n";
        else eol = "\r";
    }

    static String normalize(String s) {
        if (s.indexOf('\r') < 0) return s;
        return s.replace("\r\n", "\n").replace('\r', '\n');
    }

    private static boolean looksBinary(byte[] b) {
        int n = Math.min(b.length, BINARY_SNIFF);
        for (int i = 0; i < n; i++) if (b[i] == 0) return true;
        return false;
    }

    private static boolean decodes(byte[] b, int off, Charset cs) {
        try {
            cs.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(b, off, b.length - off));
            return true;
        } catch (CharacterCodingException e) {
            return false;
        }
    }

    private static boolean startsWith(byte[] b, int... prefix) {
        if (b.length < prefix.length) return false;
        for (int i = 0; i < prefix.length; i++) if ((b[i] & 0xFF) != prefix[i]) return false;
        return true;
    }

    private static byte[] bomBytes(Charset cs) {
        if (cs.equals(StandardCharsets.UTF_8)) return new byte[] { (byte) 0xEF, (byte) 0xBB, (byte) 0xBF };
        if (cs.equals(StandardCharsets.UTF_16LE)) return new byte[] { (byte) 0xFF, (byte) 0xFE };
        if (cs.equals(StandardCharsets.UTF_16BE)) return new byte[] { (byte) 0xFE, (byte) 0xFF };
        return new byte[0];
    }

    private void restamp(Path p) {
        try {
            stampSize = Files.size(p);
            stampTime = Files.getLastModifiedTime(p).toMillis();
        } catch (IOException e) {
            stampSize = stampTime = -1;
        }
    }

    /**
     * Write next to the target and rename over it, so a crash or full disk never leaves a
     * half-written file. Falls back to a plain write where the rename is refused (for example a
     * file held open on Windows). POSIX permissions are carried over (e.g. executable scripts).
     */
    private static void writeReplacing(Path target, byte[] bytes) throws IOException {
        Path dir = target.getParent();
        Path tmp = null;
        try {
            tmp = Files.createTempFile(dir, "." + target.getFileName() + ".", ".tmp");
            Files.write(tmp, bytes);
            if (Files.exists(target)) copyPermissions(target, tmp);
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            tmp = null;
        } catch (IOException e) {
            // Directory not writable for a temp file, or rename refused: write in place
            Files.write(target, bytes);
        } finally {
            if (tmp != null) {
                try { Files.deleteIfExists(tmp); } catch (IOException ignored) { }
            }
        }
    }

    private static void copyPermissions(Path from, Path to) {
        try {
            PosixFileAttributeView src = Files.getFileAttributeView(from, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            PosixFileAttributeView dst = Files.getFileAttributeView(to, PosixFileAttributeView.class);
            if (src == null || dst == null) return;
            Set<PosixFilePermission> perms = src.readAttributes().permissions();
            dst.setPermissions(perms);
        } catch (IOException | UnsupportedOperationException ignored) {
            // Not a POSIX file system (Windows): nothing to carry over
        }
    }
}
