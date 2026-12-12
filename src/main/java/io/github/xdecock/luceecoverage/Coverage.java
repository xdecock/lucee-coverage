package io.github.xdecock.luceecoverage;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.LongAdder;

/** Entry point for the CFML side: createObject("java", "io.github.xdecock.luceecoverage.Coverage"). */
public final class Coverage {

    private Coverage() {
    }

    /** Clears what was recorded and starts recording. */
    public static void start() {
        LineRecorder.reset();
        LineRecorder.active = true;
    }

    public static void stop() {
        LineRecorder.active = false;
    }

    /**
     * Line number -> number of executions, for every executable line of a page: 0 for a line that never ran.
     *
     * @param pageClass the compiled page, compiled while the execution log was on
     * @param path      the source file the page was compiled from
     */
    public static Map<Integer, Long> lineHits(Class<?> pageClass, String path) throws Exception {
        int[] lineStarts = lineStarts(new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8));
        Map<Integer, LongAdder> recorded = LineRecorder.HITS.get(LineRecorder.canonical(path));
        TreeMap<Integer, Long> lines = new TreeMap<>();
        for (int offset : ExecutableLines.offsets(pageClass)) {
            lines.putIfAbsent(lineOf(lineStarts, offset), 0L);
        }
        if (recorded != null) {
            recorded.forEach((offset, hits) -> lines.merge(lineOf(lineStarts, offset), hits.sum(), Long::sum));
        }
        return lines;
    }

    private static int lineOf(int[] lineStarts, int offset) {
        int index = Arrays.binarySearch(lineStarts, offset);
        return (index >= 0 ? index : -index - 2) + 1;
    }

    private static int[] lineStarts(String source) {
        int[] starts = new int[source.length() + 1];
        int n = 0;
        starts[n++] = 0;
        for (int i = 0; i < source.length(); i++) {
            if (source.charAt(i) == '\n') {
                starts[n++] = i + 1;
            }
        }
        return Arrays.copyOf(starts, n);
    }
}
