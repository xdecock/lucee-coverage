package io.github.xdecock.luceecoverage.analysis;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/**
 * The line of the {@code if} of an {@code else if}: a port of cfml/ElseIf.cfc, which stays the reference. The parser gives an else if no
 * position, only its test has one, and the test of a multi-line {@code else if (} starts on the next line. The keyword is found by reading
 * the source back from the start of the test: blanks, opening brackets and comments are skipped until the word {@code if}. When what is
 * there is not that (anything else), the line of the test is kept, which is what was reported before.
 */
final class ElseIf {

    private final String path;
    private String text; // without a byte order mark; read from the path at first use when not given
    private Comments comments;

    /** @param path the file, read when {@code text} is null */
    ElseIf(String path, String text) {
        this.path = path;
        this.text = text != null && !text.isEmpty() && text.charAt(0) == 65279 ? text.substring(1) : text;
    }

    /**
     * @param offset 0-based offset of the start of the test
     * @param line   1-based line of that offset
     * @return the line of the {@code if} keyword before it, or {@code line}
     */
    int line(int offset, int line) {
        String t = source();
        if (t == null || offset <= 0 || offset > t.length()) {
            return line;
        }
        if (comments == null) {
            comments = new Comments(t);
        }
        int p = offset;
        while (true) {
            p = comments.skipBack(p);
            if (p > 0 && t.charAt(p - 1) == '(') {
                p--;
            } else {
                break;
            }
        }
        if (p < 2 || !t.regionMatches(true, p - 2, "if", 0, 2) || (p > 2 && isWordPart(t.charAt(p - 3)))) {
            return line;
        }
        int breaks = 0;
        for (int i = p - 2; i < offset; i++) {
            if (t.charAt(i) == '\n') {
                breaks++;
            }
        }
        return line - breaks;
    }

    private static boolean isWordPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }

    /** The text of the file as the parser read it (null when there is neither a text nor a path). */
    String text() {
        return source();
    }

    private String source() {
        if (text == null) {
            if (path == null) {
                return null;
            }
            try {
                String read = new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8);
                text = !read.isEmpty() && read.charAt(0) == 65279 ? read.substring(1) : read;
            } catch (IOException | RuntimeException e) {
                // the line of the condition is kept: not a reason to lose the decisions of the file
                text = "";
            }
        }
        return text;
    }
}
