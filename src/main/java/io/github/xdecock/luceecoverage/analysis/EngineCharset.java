package io.github.xdecock.luceecoverage.analysis;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The charset Lucee reads a source with: the server's template charset, or the {@code pageencoding} of the file, which wins. Nothing of it
 * is guessed here: the engine's compiler parses the file and says which it used. Only a file where it can matter is parsed: one with a
 * byte above 127 (or a NUL: UTF-16) and no byte order mark (which wins over both). When the engine cannot say, the server's template charset (else UTF-8) is
 * assumed, {@link Reading#assumed} says so and stderr gets one line for the file.
 */
public final class EngineCharset {

    private static final Map<String, Charset> KNOWN = new ConcurrentHashMap<>();
    private static final Set<String> REPORTED = ConcurrentHashMap.newKeySet();

    private EngineCharset() {
    }

    /** A charset to read a file with, and whether it is the engine's own answer. */
    public static final class Reading {
        public final Charset charset;
        /** The engine could not say: the charset is a guess, and the lines of non-ASCII text may be off. */
        public final boolean assumed;

        public Reading(Charset charset, boolean assumed) {
            this.charset = charset;
            this.assumed = assumed;
        }
    }

    /** @param hint a class of the engine (its page's, say), or null: the thread's context class loader is asked then */
    public static Reading of(Class<?> hint, String path, byte[] bytes) {
        return from(hint == null ? null : hint.getClassLoader(), path, bytes);
    }

    /** As above, from a class loader that sees the engine's classes. */
    public static Reading from(ClassLoader loader, String path, byte[] bytes) {
        if (!matters(bytes)) {
            return new Reading(StandardCharsets.UTF_8, false);
        }
        return from(path, bytes, LegacyParser.templateCharset(loader), () -> LegacyParser.charset(loader, path));
    }

    /** @param template the template charset of the configuration asked, null when unknown; @param parse the engine's own answer, throws when it has none */
    static Reading from(String path, byte[] bytes, Charset template, java.util.function.Supplier<Charset> parse) {
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(bytes);
        // the template charset too: it is the web context's, and one file can be served by several
        String key = path + '|' + bytes.length + '|' + crc.getValue() + '|' + (template == null ? "" : template.name());
        Charset known = KNOWN.get(key);
        if (known != null) {
            return new Reading(known, false);
        }
        String why;
        try {
            known = parse.get();
            KNOWN.put(key, known);
            return new Reading(known, false);
        } catch (RuntimeException | LinkageError e) {
            why = String.valueOf(e.getMessage()).replace('\n', ' ');
        }
        // asked again next time: not remembered
        Reading assumed = new Reading(template == null ? StandardCharsets.UTF_8 : template, true);
        if (REPORTED.add(path)) {
            System.err.println("lucee-coverage: the engine cannot say which charset it reads " + path + " with (" + why + "): "
                    + assumed.charset.name() + " is assumed where a charset is needed");
        }
        return assumed;
    }

    /** Forgets what was answered for a file (it is compiled again, perhaps under another template charset). */
    public static void forget(String path) {
        KNOWN.keySet().removeIf(key -> key.startsWith(path + '|'));
        REPORTED.remove(path);
    }

    /** The text of the file as Lucee's offsets count it, see {@link SourceText#decode(byte[])}. */
    public static String read(Class<?> hint, String path) throws IOException {
        byte[] bytes = Files.readAllBytes(Paths.get(path));
        return SourceText.decode(bytes, of(hint, path, bytes).charset);
    }

    /** Whether the charset changes the text: not for ASCII (a NUL aside: it may be UTF-16), and not after a byte order mark. */
    static boolean matters(byte[] bytes) {
        if (bytes.length >= 2 && (bytes[0] == (byte) 0xFE && bytes[1] == (byte) 0xFF || bytes[0] == (byte) 0xFF && bytes[1] == (byte) 0xFE)) {
            return false;
        }
        if (bytes.length >= 3 && bytes[0] == (byte) 0xEF && bytes[1] == (byte) 0xBB && bytes[2] == (byte) 0xBF) {
            return false;
        }
        for (byte b : bytes) {
            if (b <= 0) {
                return true;
            }
        }
        return false;
    }
}
