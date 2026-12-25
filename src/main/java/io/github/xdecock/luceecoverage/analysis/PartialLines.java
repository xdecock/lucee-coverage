package io.github.xdecock.luceecoverage.analysis;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The lines where Lucee logs a line as run but a statement on it did not: a port of cfml/PartialLines.cfc, which stays the reference.
 *
 * <p>{@code lines( path )} adds the hits of the statements that start on a line, so a line of {@code f = function() { return 1; };} reads 1
 * after the assignment ran, whether the function was called or not: the body is a statement of its own (its own offset, its own count),
 * on the same line. Nothing is guessed here: a line is partial when two or more statements start on it (the offsets Lucee logs, the same
 * ones that give {@code lines()}) and some of them ran and some did not. It needs no parse of the source, so it is the same on every engine
 * and does not depend on the AST. What it says is "a statement that starts on this line never ran", not which part of the line it is: the
 * statements that ran as often as each other are not told apart, and a statement that ran is not known to have run to its end.
 */
public final class PartialLines {

    private PartialLines() {
    }

    /** The one reason there is today: a statement that starts on the line ran, another that starts on it did not. */
    public static final String STATEMENTS_NOT_RUN = "statements-not-run";

    /**
     * @param offsets statement offset (an Integer, or a String of one, as the keys of a CFML struct are) -> hits, as {@code lines()} reads them
     * @param source  the text of the file as the recorder reads it (UTF-8; a byte order mark, which the offsets do not count, is left out)
     * @return {line, reason, statements, notRun} per partial line, by line
     */
    public static List<Map<String, Object>> find(Map<?, ?> offsets, String source) {
        int[] starts = lineStarts(SourceText.withoutByteOrderMark(source));
        // line -> {statements, notRun, ran}
        Map<Integer, int[]> byLine = new TreeMap<>();
        for (Map.Entry<?, ?> entry : offsets.entrySet()) {
            int offset = Integer.parseInt(String.valueOf(entry.getKey()));
            long hits = ((Number) entry.getValue()).longValue();
            int[] counts = byLine.computeIfAbsent(lineOf(starts, offset), k -> new int[3]);
            counts[0]++;
            if (hits > 0) {
                counts[2]++;
            } else {
                counts[1]++;
            }
        }
        List<Map<String, Object>> found = new ArrayList<>();
        for (Map.Entry<Integer, int[]> entry : byLine.entrySet()) {
            int[] counts = entry.getValue();
            if (counts[1] > 0 && counts[2] > 0) {
                Map<String, Object> partial = new LinkedHashMap<>();
                partial.put("line", entry.getKey());
                partial.put("reason", STATEMENTS_NOT_RUN);
                partial.put("statements", counts[0]);
                partial.put("notRun", counts[1]);
                found.add(partial);
            }
        }
        return found;
    }

    // the same as the line of an offset in Coverage.pageHitsOf()
    private static int lineOf(int[] starts, int offset) {
        int index = Arrays.binarySearch(starts, offset);
        return (index >= 0 ? index : -index - 2) + 1;
    }

    private static int[] lineStarts(String source) {
        int[] starts = new int[source.length() + 1];
        int n = 0;
        starts[n++] = 0;
        for (int i = 0; i < source.length(); i++) {
            if (SourceText.isLineEnd(source, i)) {
                starts[n++] = i + 1;
            }
        }
        return Arrays.copyOf(starts, n);
    }
}
