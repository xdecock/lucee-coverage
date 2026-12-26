package io.github.xdecock.luceecoverage.agent;

import java.nio.charset.StandardCharsets;
import java.util.BitSet;

import io.github.xdecock.luceecoverage.analysis.SourceText;

/**
 * The lines of a CFML source where an expression with a branch in it may be: a ternary ({@code ?}, which holds the Elvis
 * operator {@code ?:} too), {@code &&}, {@code ||}, or the words {@code and} / {@code or}. Only those are branches that
 * {@code Expressions.cfc} reports, so a function with none of them on its lines does not need a probe at all (see
 * {@link Transformer}). The scan looks at the text, not at a parse: it also finds those characters in a string or a comment,
 * which only costs probes, and never misses one. A statement spread over several lines is taken whole, the lines of an
 * expression are not those of its jumps.
 */
final class ExpressionLines {

    private ExpressionLines() {
    }

    /**
     * As {@link #scan(CharSequence)}, from the bytes of the file. The engine's charset is not asked here (inside its compilation): a UTF-16 byte
     * order mark says it; without one, a NUL byte says that the file may not keep ASCII as it is (UTF-16 under the server's template charset).
     *
     * @return null when the lines cannot be told: the page keeps all its probes
     */
    static BitSet scan(byte[] source) {
        boolean marked = source.length >= 2 && (source[0] == (byte) 0xFE && source[1] == (byte) 0xFF || source[0] == (byte) 0xFF && source[1] == (byte) 0xFE);
        if (!marked) {
            for (byte b : source) {
                if (b == 0) {
                    return null;
                }
            }
        }
        return scan(SourceText.raw(source, StandardCharsets.ISO_8859_1));
    }

    /**
     * @param source the file, as text (only ASCII is looked for)
     * @return the line numbers (1-based) that may hold an expression with a branch
     */
    static BitSet scan(CharSequence source) {
        int length = source.length();
        BitSet marked = new BitSet();
        // [start of line, end of line) of every line; a lone CR is a line break too
        int line = 1;
        int start = 0;
        int firstOfStatement = 1;
        boolean pending = false;
        for (int i = 0; i <= length; i++) {
            boolean last = i == length;
            char c = last ? '\n' : source.charAt(i);
            if (c != '\n' && c != '\r') {
                continue;
            }
            if (c == '\r' && i + 1 < length && source.charAt(i + 1) == '\n') {
                continue; // the line ends at the LF
            }
            int end = c == '\n' && i > start && source.charAt(i - 1) == '\r' ? i - 1 : i;
            if (hasBranch(source, start, end)) {
                pending = true;
            }
            if (completes(source, start, end)) {
                if (pending) {
                    marked.set(firstOfStatement, line + 1);
                }
                pending = false;
                firstOfStatement = line + 1;
            }
            line++;
            start = i + 1;
        }
        if (pending) {
            marked.set(firstOfStatement, line + 1);
        }
        return marked;
    }

    /** A line that ends a statement (or has nothing on it), after which the next one starts another. */
    private static boolean completes(CharSequence s, int start, int end) {
        int e = end;
        while (e > start && (s.charAt(e - 1) == ' ' || s.charAt(e - 1) == '\t')) {
            e--;
        }
        if (e == start) {
            return true;
        }
        char c = s.charAt(e - 1);
        return c == ';' || c == '{' || c == '}' || c == '>';
    }

    private static boolean hasBranch(CharSequence s, int start, int end) {
        for (int i = start; i < end; i++) {
            char c = s.charAt(i);
            if (c == '?') {
                return true;
            }
            if ((c == '&' || c == '|') && i + 1 < end && s.charAt(i + 1) == c) {
                return true;
            }
            if ((c == 'a' || c == 'A' || c == 'o' || c == 'O') && isWord(s, i, end, c == 'a' || c == 'A' ? "and" : "or")) {
                return true;
            }
        }
        return false;
    }

    private static boolean isWord(CharSequence s, int at, int end, String word) {
        int n = word.length();
        if (at + n > end) {
            return false;
        }
        for (int k = 0; k < n; k++) {
            if (Character.toLowerCase(s.charAt(at + k)) != word.charAt(k)) {
                return false;
            }
        }
        boolean before = at == 0 || !Character.isLetterOrDigit(s.charAt(at - 1)) && s.charAt(at - 1) != '_';
        boolean after = at + n == end || !Character.isLetterOrDigit(s.charAt(at + n)) && s.charAt(at + n) != '_';
        return before && after;
    }
}
