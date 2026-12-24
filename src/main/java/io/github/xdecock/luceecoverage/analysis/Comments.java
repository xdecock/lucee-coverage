package io.github.xdecock.luceecoverage.analysis;

/**
 * Reads past blanks and comments in a script source, backward or forward: a port of cfml/Comments.cfc, which stays the reference.
 * Offsets are 0-based UTF-16 units; a position is the offset of the char after the one last read.
 */
final class Comments {

    private static final String BLANKS = " \t\n\r\f";

    private final String t;
    /** Where each line starts, and for the lines looked at where its // comment starts (-1: none): a line is read once. */
    private int[] starts;
    private int[] commentAt;

    /** For many reads of one text: what was read of a line is kept. */
    Comments(String text) {
        this.t = text;
    }

    /** The position after the last char that is neither a blank nor in a comment, reading back from {@code p}. */
    static int skipBack(String t, int p) {
        return new Comments(t).skipBack(p);
    }

    /** Same, on the text of this instance. */
    int skipBack(int p) {
        while (true) {
            while (p > 0 && BLANKS.indexOf(t.charAt(p - 1)) >= 0) {
                p--;
            }
            if (p >= 2 && t.startsWith("*/", p - 2)) {
                int open = t.lastIndexOf("/*", p - 3);
                if (open < 0) {
                    return p;
                }
                p = open;
                continue;
            }
            int comment = lineComment(p);
            if (comment < 0) {
                return p;
            }
            p = comment;
        }
    }

    /** The position of the first char that is neither a blank nor in a comment, reading on from {@code p}. */
    static int skipForward(String t, int p) {
        while (true) {
            while (p < t.length() && BLANKS.indexOf(t.charAt(p)) >= 0) {
                p++;
            }
            if (t.startsWith("//", p)) {
                int end = t.indexOf('\n', p);
                p = end < 0 ? t.length() : end;
            } else if (t.startsWith("/*", p)) {
                int close = t.indexOf("*/", p + 2);
                if (close < 0) {
                    return p;
                }
                p = close + 2;
            } else {
                return p;
            }
        }
    }

    // where a // comment starts on the line that holds the position, before it (outside strings and /* */ comments); -1 when none does
    private int lineComment(int p) {
        if (starts == null) {
            int lines = 1;
            for (int i = t.indexOf('\n'); i >= 0; i = t.indexOf('\n', i + 1)) {
                lines++;
            }
            starts = new int[lines];
            for (int i = t.indexOf('\n'), line = 1; i >= 0; i = t.indexOf('\n', i + 1)) {
                starts[line++] = i + 1;
            }
            commentAt = new int[lines];
            java.util.Arrays.fill(commentAt, -2); // not looked at
        }
        int line = java.util.Arrays.binarySearch(starts, p);
        if (line < 0) {
            line = -line - 2;
        }
        if (commentAt[line] == -2) {
            commentAt[line] = firstLineComment(starts[line], line + 1 < starts.length ? starts[line + 1] - 1 : t.length());
        }
        return commentAt[line] < p ? commentAt[line] : -1;
    }

    // the first // of the line [from, end) that is code; a /* */ that does not close on the line hides the rest of it
    private int firstLineComment(int from, int end) {
        int i = from;
        char quote = 0;
        while (i < end) {
            char c = t.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                }
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (t.startsWith("//", i)) {
                return i;
            } else if (t.startsWith("/*", i)) {
                int close = t.indexOf("*/", i + 2);
                if (close < 0 || close + 2 > end) {
                    return -1;
                }
                i = close + 1;
            }
            i++;
        }
        return -1;
    }
}
