package io.github.xdecock.luceecoverage.analysis;

import java.nio.charset.StandardCharsets;

/** What the recorder and the analysis both need to know of a source text: where its comments end, its lines and its first visible character. */
public final class SourceText {

    private SourceText() {
    }

    /**
     * The text of a source file as Lucee's offsets count it: a byte order mark is not part of it.
     */
    public static String decode(byte[] bytes) {
        return withoutByteOrderMark(new String(bytes, StandardCharsets.UTF_8));
    }

    public static String withoutByteOrderMark(String text) {
        return !text.isEmpty() && text.charAt(0) == '\uFEFF' ? text.substring(1) : text;
    }

    /**
     * Where the first character that is neither whitespace nor in a CFML comment is, from {@code at} on, crossing at most {@code lineEnds}
     * line ends outside the comments (the ones the literal text has before its own): -1 when there is none.
     */
    public static int firstVisible(String source, int at, int lineEnds) {
        int i = Math.max(at, 0);
        while (i < source.length()) {
            if (source.startsWith("<!---", i)) {
                i = endOfCfmlComment(source, i);
            } else if (Character.isWhitespace(source.charAt(i))) {
                if (isLineEnd(source, i) && --lineEnds < 0) {
                    return -1;
                }
                i++;
            } else {
                return i;
            }
        }
        return -1;
    }

    /** How many lines end before {@code end}. */
    public static int lineEnds(String text, int end) {
        int lines = 0;
        for (int i = 0; i < end; i++) {
            if (isLineEnd(text, i)) {
                lines++;
            }
        }
        return lines;
    }

    /** A line ends at a line feed, a carriage return or both (old Mac files have the carriage return alone). */
    public static boolean isLineEnd(String text, int i) {
        char c = text.charAt(i);
        return c == '\n' || c == '\r' && (i + 1 >= text.length() || text.charAt(i + 1) != '\n');
    }

    /** CFML comments nest: {@code <!--- a <!--- b ---> c --->} is one comment. */
    public static int endOfCfmlComment(String source, int start) {
        int depth = 0;
        int i = start;
        while (i < source.length()) {
            if (source.startsWith("<!---", i)) {
                depth++;
                i += 5;
            } else if (source.startsWith("--->", i)) {
                depth--;
                i += 4;
                if (depth == 0) {
                    return i;
                }
            } else {
                i++;
            }
        }
        return source.length();
    }
}
