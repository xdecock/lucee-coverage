package io.github.xdecock.luceecoverage;

import java.io.File;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * What was recorded, with no reference to Lucee's classes so that the Java agent (which lives outside Lucee's class
 * loaders) can share it with the OSGi bundle's {@link LineRecorder}.
 */
public final class Recorder {

    /** canonical file path -> (char offset -> hits) */
    static final Map<String, Map<Integer, LongAdder>> HITS = new ConcurrentHashMap<>();

    /** Off until a capture begins, so the log can stay configured without recording everything. */
    public static volatile boolean active = false;

    private Recorder() {
    }

    public static void record(String canonicalPath, int position) {
        HITS.computeIfAbsent(canonicalPath, p -> new ConcurrentHashMap<>())
            .computeIfAbsent(position, p -> new LongAdder())
            .increment();
    }

    public static String canonical(String path) {
        try {
            return new File(path).getCanonicalPath();
        } catch (Exception e) {
            return path;
        }
    }

    static void reset() {
        HITS.clear();
    }
}
