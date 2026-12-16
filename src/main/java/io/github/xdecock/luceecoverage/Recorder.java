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

    /**
     * (current template, statement id) -> the counter that statement adds to. Lucee gives every statement of a compiled page
     * an id that does not change between calls, and the page that holds the statement does not change either: where a hit
     * goes is worked out once (see {@link LineRecorder}) and every other hit of that statement is one map read and an
     * increment. Cleared by {@link #reset()}, with {@link #generation} so that a hit resolved before a reset cannot be
     * cached after it (its counter would belong to the cleared maps).
     */
    private static final Map<Object, Map<String, LongAdder>> SITES = new ConcurrentHashMap<>();

    private static volatile int generation;

    /** Off until a capture begins, so the log can stay configured without recording everything. */
    public static volatile boolean active = false;

    private Recorder() {
    }

    public static void record(String canonicalPath, int position) {
        counter(canonicalPath, position).increment();
    }

    public static void record(Class<?> pageClass, int position) {
        counter(pageClass, position).increment();
    }

    public static LongAdder counter(String canonicalPath, int position) {
        return HITS.computeIfAbsent(canonicalPath, p -> new ConcurrentHashMap<>())
            .computeIfAbsent(position, p -> new LongAdder());
    }

    public static LongAdder counter(Class<?> pageClass, int position) {
        return HITS_BY_PAGE.computeIfAbsent(pageClass, p -> new ConcurrentHashMap<>())
            .computeIfAbsent(position, p -> new LongAdder());
    }

    /** The counter already worked out for a statement, or null the first time it is seen (or when Lucee gave no id). */
    public static LongAdder site(Object currentTemplate, String id) {
        if (id == null) {
            return null;
        }
        Map<String, LongAdder> ids = SITES.get(currentTemplate);
        return ids == null ? null : ids.get(id);
    }

    /** Read before working out where a hit goes, and give back to {@link #cache}. */
    public static int generation() {
        return generation;
    }

    /** Remembers the counter of a statement, unless a reset happened since {@code generation} was read. */
    public static void cache(Object currentTemplate, String id, LongAdder counter, int generation) {
        if (id == null || generation != Recorder.generation) {
            return;
        }
        SITES.computeIfAbsent(currentTemplate, t -> new ConcurrentHashMap<>()).put(id, counter);
        if (generation != Recorder.generation) {
            SITES.clear();
        }
    }

    public static String canonical(String path) {
        try {
            return new File(path).getCanonicalPath();
        } catch (Exception e) {
            return path;
        }
    }

    static void reset() {
        generation++;
        SITES.clear();
        HITS.clear();
        HITS_BY_PAGE.clear();
    }
}
