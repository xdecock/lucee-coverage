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

    /**
     * Compiled page class -> (char offset -> hits). The class that calls {@code exeLogStart} is the page of the file that
     * contains the statement, also for a closure running on behalf of another file, where the template Lucee reports as
     * current is the caller's. Only those statements are recorded here (the page class differs from the one of the current
     * template); every other statement stays in {@link #HITS}, keyed by path, which also holds for a file reached through
     * several mappings (one compiled class per mapping).
     */
    static final Map<Class<?>, Map<Integer, LongAdder>> HITS_BY_PAGE = new ConcurrentHashMap<>();

    /** Off until a capture begins, so the log can stay configured without recording everything. */
    public static volatile boolean active = false;

    private Recorder() {
    }

    public static void record(String canonicalPath, int position) {
        HITS.computeIfAbsent(canonicalPath, p -> new ConcurrentHashMap<>())
            .computeIfAbsent(position, p -> new LongAdder())
            .increment();
    }

    public static void record(Class<?> pageClass, int position) {
        HITS_BY_PAGE.computeIfAbsent(pageClass, p -> new ConcurrentHashMap<>())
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
        HITS_BY_PAGE.clear();
    }
}
