package io.github.xdecock.luceecoverage;

import java.io.File;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/**
 * What was recorded, with no reference to Lucee's classes so that the Java agent (which lives outside Lucee's class
 * loaders) can share it with the OSGi bundle's {@link LineRecorder}.
 *
 * Everything recorded lives in one {@link State}, and a reset swaps in a new one. A hit reads the state once and does all
 * of its work (finding the counter, remembering it, incrementing it) on that state: a hit that began before a reset can only
 * touch the state that the reset dropped, and never the counters of the capture that follows.
 */
public final class Recorder {

    /** One capture: the hits, and where each statement's hits go. */
    public static final class State {
        /** canonical file path -> (char offset -> hits) */
        final Map<String, Map<Integer, LongAdder>> hits = new ConcurrentHashMap<>();

        /**
         * Compiled page class -> (char offset -> hits). The class that calls {@code exeLogStart} is the page of the file that
         * contains the statement, also for a closure running on behalf of another file, where the template Lucee reports as
         * current is the caller's. Only those statements are recorded here (the page class differs from the one of the current
         * template); every other statement stays in {@link #hits}, keyed by path, which also holds for a file reached through
         * several mappings (one compiled class per mapping).
         */
        final Map<Class<?>, Map<Integer, LongAdder>> hitsByPage = new ConcurrentHashMap<>();

        /**
         * (current template, statement id) -> the counter that statement adds to. Lucee gives every statement of a compiled
         * page an id that does not change between calls, and the page that holds the statement does not change either: where a
         * hit goes is worked out once (see {@link LineRecorder}) and every other hit of that statement is two map reads and an
         * increment.
         */
        private final Map<Object, Map<String, Site>> sites = new ConcurrentHashMap<>();

        /** How many counters this capture holds: what the budget (see {@link Recorder#maxEntries()}) is checked against. */
        private final AtomicLong entries = new AtomicLong();
        private final AtomicBoolean warned = new AtomicBoolean();
        /** Where the hits of a statement go once the budget is spent: counted, kept nowhere, never cached. */
        private final LongAdder overflow = new LongAdder();

        public LongAdder counter(String canonicalPath, int position) {
            Map<Integer, LongAdder> offsets = hits.get(canonicalPath);
            LongAdder known = offsets == null ? null : offsets.get(position);
            if (known != null) {
                return known;
            }
            if (!reserve()) {
                return overflow;
            }
            boolean[] created = {false};
            LongAdder counter = hits.computeIfAbsent(canonicalPath, p -> new ConcurrentHashMap<>())
                .computeIfAbsent(position, p -> {
                    created[0] = true;
                    return new LongAdder();
                });
            release(created[0]);
            return counter;
        }

        public LongAdder counter(Class<?> pageClass, int position) {
            Map<Integer, LongAdder> offsets = hitsByPage.get(pageClass);
            LongAdder known = offsets == null ? null : offsets.get(position);
            if (known != null) {
                return known;
            }
            if (!reserve()) {
                return overflow;
            }
            boolean[] created = {false};
            LongAdder counter = hitsByPage.computeIfAbsent(pageClass, p -> new ConcurrentHashMap<>())
                .computeIfAbsent(position, p -> {
                    created[0] = true;
                    return new LongAdder();
                });
            release(created[0]);
            return counter;
        }

        /** Takes one counter's worth of the budget; false (and a warning, once) when it is spent. */
        private boolean reserve() {
            if (entries.incrementAndGet() <= maxEntries()) {
                return true;
            }
            entries.decrementAndGet();
            if (warned.compareAndSet(false, true)) {
                System.err.println("lucee-coverage: the budget of " + maxEntries() + " recorded statements is spent; statements seen for the first time are no longer recorded."
                    + " Raise it with -Dlucee.coverage.maxEntries=<n>, LUCEE_COVERAGE_MAX_ENTRIES or Coverage.setMaxEntries(n).");
            }
            return false;
        }

        /** Gives the budget back when another thread created the counter first. */
        private void release(boolean created) {
            if (!created) {
                entries.decrementAndGet();
            }
        }

        /** Counters held by this capture. */
        public long entries() {
            return entries.get();
        }

        /** Hits that found no counter and no room for one: above 0 the figures of this capture are short. */
        public long dropped() {
            return overflow.sum();
        }

        /** The counter already worked out for a statement, or null the first time it is seen (or when Lucee gave no id). */
        public LongAdder site(Object currentTemplate, String id, int position) {
            if (id == null) {
                return null;
            }
            Map<String, Site> ids = sites.get(currentTemplate);
            Site site = ids == null ? null : ids.get(id);
            // The offset must match too: a closure from another file can report an id that the current template also uses.
            return site != null && site.position == position ? site.counter : null;
        }

        /** Remembers the counter of a statement (one of this state's own counters). */
        public void cache(Object currentTemplate, String id, int position, LongAdder counter) {
            // The overflow adder is not a statement's counter: caching it would send every later hit of the statement there for good.
            if (id != null && counter != overflow) {
                sites.computeIfAbsent(currentTemplate, t -> new ConcurrentHashMap<>()).put(id, new Site(position, counter));
            }
        }

        private static final class Site {
            final int position;
            final LongAdder counter;

            Site(int position, LongAdder counter) {
                this.position = position;
                this.counter = counter;
            }
        }
    }

    private static volatile State state = new State();

    /** Explicit budget; 0 means the automatic one (see {@link #maxEntries()}). */
    private static volatile int configuredMax = initialMax();

    /** Off until a capture begins, so the log can stay configured without recording everything. */
    public static volatile boolean active = false;

    private Recorder() {
    }

    /** The capture in progress: read it once per hit and use it for the whole hit. */
    public static State state() {
        return state;
    }

    public static void record(String canonicalPath, int position) {
        state.counter(canonicalPath, position).increment();
    }

    public static void record(Class<?> pageClass, int position) {
        state.counter(pageClass, position).increment();
    }

    static Map<Integer, LongAdder> hitsOf(String canonicalPath) {
        return state.hits.get(canonicalPath);
    }

    static Map<Integer, LongAdder> hitsOf(Class<?> pageClass) {
        return state.hitsByPage.get(pageClass);
    }

    public static String canonical(String path) {
        try {
            return new File(path).getCanonicalPath();
        } catch (Exception e) {
            return path;
        }
    }

    static void reset() {
        state = new State();
    }

    /**
     * How many distinct statements a capture records. A mutation run, or a server that generates code, can execute an endless
     * number of them; this bounds what the recorder holds. The one set with {@link #setMaxEntries(int)},
     * {@code -Dlucee.coverage.maxEntries} or {@code LUCEE_COVERAGE_MAX_ENTRIES}, or else a tenth of the heap at about
     * 100 bytes a counter, between 250 000 and 10 million.
     */
    public static int maxEntries() {
        int configured = configuredMax;
        if (configured > 0) {
            return configured;
        }
        long share = Runtime.getRuntime().maxMemory() / 10 / 100;
        return (int) Math.max(250_000L, Math.min(10_000_000L, share));
    }

    /** Sets the budget (0 is the automatic one). It can change while recording: a lower one stops new counters, it removes none. */
    public static void setMaxEntries(int max) {
        configuredMax = Math.max(0, max);
    }

    private static int initialMax() {
        String value = System.getProperty("lucee.coverage.maxEntries", System.getenv("LUCEE_COVERAGE_MAX_ENTRIES"));
        try {
            return value == null || value.trim().isEmpty() ? 0 : Math.max(0, Integer.parseInt(value.trim()));
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
