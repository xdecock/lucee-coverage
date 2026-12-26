package io.github.xdecock.luceecoverage;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.zip.CRC32;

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
         * canonical file path -> the CRC-32 of its source, read when this capture first recorded a statement of the file: what the figures
         * belong to (the stale-source rule).
         */
        private final Map<String, Source> sources = new ConcurrentHashMap<>();
        /**
         * Held shared by a first hit while it publishes what belongs together (the note of the source, the counter, the remembered site) and
         * exclusively by {@link #forget}, so that neither a source nor a counter of the earlier compilation outlives the other. A remembered
         * counter is used without it. Taken before a request's lock and the fold lock, never under them.
         */
        private final ReentrantReadWriteLock publication = new ReentrantReadWriteLock();
        /** True once a file got no entry in {@link #sources}: from then on a file with figures and no entry is of an unknown source. */
        private volatile boolean sourcesRefused;

        Lock publication() {
            return publication.readLock();
        }

        boolean sourcesRefused() {
            return sourcesRefused;
        }

        /** Page classes of statements kept by class -> the path of their source, "" while it could not be told. */
        private final Map<Class<?>, String> classPaths = new ConcurrentHashMap<>();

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
        /**
         * The statements remembered as dropped, in two generations (an approximate LRU that costs nothing per hit): new ones go to
         * {@code recentDropped}; when it holds half the limit, it becomes {@code olderDropped} and the older generation is forgotten.
         * A statement found in the older generation moves to the recent one, so what is still being hit survives every rotation and
         * what is not ages out: if the hot code moves, the cache follows within one rotation.
         */
        private volatile Map<Object, Map<String, Site>> recentDropped = new ConcurrentHashMap<>();
        private volatile Map<Object, Map<String, Site>> olderDropped = new ConcurrentHashMap<>();
        private final AtomicLong recentDroppedSize = new AtomicLong();
        /** False until a statement has been dropped: a capture that stays in its budget never looks at the generations. */
        private volatile boolean anyDropped = false;
        private final AtomicBoolean warned = new AtomicBoolean();
        private volatile int spentAt = 0;
        /** Where the hits of a statement go once the budget is spent: counted, kept nowhere, never cached. */
        private final LongAdder overflow = new LongAdder();

        /**
         * Bumped at the end of every {@link #forget}: a log that keeps counters of this capture for itself (see {@link StatementLog}) drops
         * them when it sees the number change. A new capture is a new {@code State}, which the log tells apart by identity.
         */
        private final java.util.concurrent.atomic.AtomicInteger epoch = new java.util.concurrent.atomic.AtomicInteger();

        /** What {@link #forget} has changed so far: a counter a log remembered under an earlier number may have been dropped. */
        public int epoch() {
            return epoch.get();
        }

        /** Whether the counter is the one that counts what has no room: a log never remembers it (a statement without a counter may get one later). */
        boolean isOverflow(LongAdder counter) {
            return counter == overflow;
        }

        /**
         * Reads and keeps the CRC-32 of the file, the first time only: called when a statement is worked out, never on a remembered one. No more
         * files are kept than the budget has statements (a mutation run generates them without end): past that the source of a file is not
         * known, and what is recorded of it (a request has a budget of its own) is stale.
         *
         * @return the file's entry, which a request keeps for its own report; null past that bound
         */
        Source noteSource(String canonicalPath) {
            Source source = sources.get(canonicalPath);
            if (source == null) {
                if (sources.size() >= maxEntries()) {
                    sourcesRefused = true;
                    return null;
                }
                source = sources.computeIfAbsent(canonicalPath, Source::new);
            }
            source.crc32(); // read here, outside the map's lock: only a thread that wants this file waits for it
            return source;
        }

        /** The CRC-32 noted for the file, "" when it could not be read, null when this capture recorded nothing of it. */
        String source(String canonicalPath) {
            Source source = sources.get(canonicalPath);
            return source == null ? null : source.crc32();
        }

        /** The path noted for the source of a page class: "" when it could not be told, null when it was not looked for. */
        String classPath(Class<?> pageClass) {
            return classPaths.get(pageClass);
        }

        void classPath(Class<?> pageClass, String canonicalPath) {
            if (classPaths.size() < maxEntries() || classPaths.containsKey(pageClass)) {
                classPaths.put(pageClass, canonicalPath);
            }
        }

        public LongAdder counter(String canonicalPath, int position) {
            return counter(hits, canonicalPath, position);
        }

        public LongAdder counter(Class<?> pageClass, int position) {
            return counter(hitsByPage, pageClass, position);
        }

        private <K> LongAdder counter(Map<K, Map<Integer, LongAdder>> byKey, K key, int position) {
            Map<Integer, LongAdder> offsets = byKey.get(key);
            LongAdder known = offsets == null ? null : offsets.get(position);
            if (known != null) {
                return known;
            }
            // The budget is read before the map of the file, so that a thread that took the last slot (it builds the map first) is seen here.
            boolean full = entries.get() >= maxEntries();
            // With no room the map of a file that has none is not built (a mutation run would leave one empty map per generated file).
            Map<Integer, LongAdder> map = full ? byKey.get(key) : byKey.computeIfAbsent(key, k -> new ConcurrentHashMap<>());
            if (map == null) {
                noteSpent();
                return overflow;
            }
            // The room is taken inside the insert, which is atomic per statement: threads that meet the same statement for the first time
            // share one counter and one slot, and a statement that fits is never partly counted as dropped.
            LongAdder counter = map.computeIfAbsent(position, p -> reserve() ? new LongAdder() : null);
            return counter != null ? counter : overflow;
        }

        /** Takes one counter's worth of the budget; false (and a warning, once) when it is spent. */
        private boolean reserve() {
            if (entries.incrementAndGet() <= maxEntries()) {
                return true;
            }
            entries.decrementAndGet();
            noteSpent();
            return false;
        }

        /** The first time the budget is found spent: remembers which budget it was and says so on stderr. */
        private void noteSpent() {
            if (warned.compareAndSet(false, true)) {
                int limit = maxEntries();
                spentAt = limit;
                System.err.println("lucee-coverage: the budget of " + limit + " recorded statements is spent; statements seen for the first time are no longer recorded."
                    + " Raise it with -Dlucee.coverage.maxEntries=<n>, LUCEE_COVERAGE_MAX_ENTRIES or Coverage.setMaxEntries(n).");
            }
        }

        /** The budget that was spent in this capture (it may have been raised since), or 0 when it never was. */
        public int spentAt() {
            return spentAt;
        }

        /** path -> hits recorded under it at offsets the loaded page does not list, as of the last time the page was measured. */
        private final Map<String, Long> stale = new ConcurrentHashMap<>();

        /** Set by {@link Coverage} each time it measures a page: what the filter on the page's offsets left out (0 clears it). */
        void stale(String path, long hits) {
            if (hits > 0) {
                stale.put(path, hits);
            } else {
                stale.remove(path);
            }
        }

        /** Hits that were recorded and not reported because the loaded page has no statement at their offset. */
        public long staleHits() {
            long sum = 0;
            for (long hits : stale.values()) {
                sum += hits;
            }
            return sum;
        }

        /**
         * Drops what this capture recorded for one file whose source was compiled again: the hits keyed by its path, those keyed by the
         * classes of its earlier compilation, and every remembered counter (the cache of sites is keyed by the template that ran, which a
         * recompilation keeps, so it may point at counters that were just dropped: it is rebuilt, one lookup per statement, by the hits to come).
         */
        public void forget(String canonicalPath, java.util.Collection<Class<?>> pageClasses) {
            publication.writeLock().lock();
            try {
                Requests.forget(this, canonicalPath, pageClasses); // first: a part that ends meanwhile folds what is left into the counters dropped below
                long removed = 0;
                Map<Integer, LongAdder> byPath = hits.remove(canonicalPath);
                if (byPath != null) {
                    removed += byPath.size();
                }
                for (Class<?> pageClass : pageClasses) {
                    Map<Integer, LongAdder> byPage = hitsByPage.remove(pageClass);
                    if (byPage != null) {
                        removed += byPage.size();
                    }
                }
                entries.addAndGet(-removed);
                stale.remove(canonicalPath);
                sources.remove(canonicalPath);
                classPaths.keySet().removeAll(pageClasses);
                sites.clear();
                recentDropped = new ConcurrentHashMap<>();
                olderDropped = new ConcurrentHashMap<>();
                recentDroppedSize.set(0);
                // At the end, after the counters are gone: a log that reads the number first and then a counter cannot keep a dropped one under the new number.
                epoch.incrementAndGet();
            } finally {
                publication.writeLock().unlock();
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

        /** Hits a request could not record (its own budget was spent), added when its counters are folded into this capture. */
        void addDropped(long hits) {
            if (hits > 0) {
                overflow.add(hits);
            }
        }

        /** The counter already worked out for a statement, or null the first time it is seen (or when Lucee gave no id). */
        public LongAdder site(Object currentTemplate, String id, int position) {
            if (id == null) {
                return null;
            }
            Site site = find(sites, currentTemplate, id, position);
            if (site != null) {
                return site.counter;
            }
            if (!anyDropped) {
                return null;
            }
            // A statement remembered as dropped is worked out again once the budget has room: it may get a counter now.
            if (entries.get() < maxEntries()) {
                return null;
            }
            site = find(recentDropped, currentTemplate, id, position);
            if (site == null) {
                site = find(olderDropped, currentTemplate, id, position);
                if (site != null) {
                    remember(currentTemplate, id, site); // still being hit: it moves to the recent generation
                }
            }
            return site == null ? null : site.counter;
        }

        /** The offset must match too: a closure from another file can report an id that the current template also uses. */
        private static Site find(Map<Object, Map<String, Site>> from, Object currentTemplate, String id, int position) {
            Map<String, Site> ids = from.get(currentTemplate);
            Site site = ids == null ? null : ids.get(id);
            return site != null && site.position == position ? site : null;
        }

        /**
         * Remembers the counter of a statement (one of this state's own counters), or that it has none because the budget is spent:
         * its hits are then counted as dropped for the price of two map reads, not of working out where they go on every hit.
         * What is remembered as dropped is bounded (see {@link Recorder#droppedSitesLimit()}) and the least recently hit is forgotten first.
         */
        public void cache(Object currentTemplate, String id, int position, LongAdder counter) {
            if (id == null) {
                return;
            }
            Site site = new Site(position, counter);
            if (counter == overflow) {
                anyDropped = true;
                remember(currentTemplate, id, site);
            } else {
                sites.computeIfAbsent(currentTemplate, t -> new ConcurrentHashMap<>()).put(id, site);
            }
        }

        /**
         * Puts a statement in the recent generation, rotating first when that one is full. One lock for both, so that a write cannot land
         * in a generation another thread has just retired and the size always counts the generation it is in. It is taken on first hits and
         * when an older statement moves back (once per statement per rotation), never on the hit path of a statement already in the recent one.
         */
        private synchronized void remember(Object currentTemplate, String id, Site site) {
            if (recentDroppedSize.get() >= droppedSitesLimit() / 2) {
                olderDropped = recentDropped; // the older generation is forgotten
                recentDropped = new ConcurrentHashMap<>();
                recentDroppedSize.set(0);
            }
            Site replaced = recentDropped.computeIfAbsent(currentTemplate, t -> new ConcurrentHashMap<>()).put(id, site);
            if (replaced == null) {
                recentDroppedSize.incrementAndGet();
            }
        }

        /** The source of one file as this capture first saw it run. */
        static final class Source {
            private final String path;
            private volatile String crc32;

            private Source(String path) {
                this.path = path;
            }

            /** Read once: "" when the file could not be read. */
            String crc32() {
                String known = crc32;
                if (known != null) {
                    return known;
                }
                synchronized (this) { // the first readers only
                    if (crc32 == null) {
                        crc32 = sourceCrc(path);
                    }
                    return crc32;
                }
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

    /** What a recorded statement costs on the heap, counter, map entries and cached site together (measured: 200 to 250 bytes). */
    static final int BYTES_PER_ENTRY = 250;

    /** The most statements a configured budget can ask for in this JVM: see {@link #ceilingFor(long)}. */
    private static final int CEILING = ceilingFor(Runtime.getRuntime().maxMemory());

    /** Explicit budget, never above the ceiling; 0 means the automatic one (see {@link #maxEntries()}). */
    private static volatile int configuredMax = clamp(initialMax());

    /** Off until a capture begins, so the log can stay configured without recording everything. */
    public static volatile boolean active = false;

    /**
     * True while a scratch request ({@link Requests#scratch}) is open: the logs let an event through to {@link StatementLog#hit}, which keeps
     * only the one of a thread that has a scratch part (see there). Read after {@link #active} so a capture costs nothing more.
     */
    public static volatile boolean scratch = false;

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

    /**
     * The canonical form of a path. A path that cannot be resolved is refused, not taken as written: what is compared with a folder, or read, is
     * then never a path with a ".." or a link still in it.
     *
     * @throws UncheckedIOException when the file system cannot resolve the path
     */
    public static String canonical(String path) {
        try {
            return new File(path).getCanonicalPath();
        } catch (IOException e) {
            throw new UncheckedIOException("cannot resolve the path " + path + ": " + e.getMessage(), e);
        }
    }

    /** The CRC-32 of bytes as the reports write it: 8 lowercase hex digits. */
    static String crc32(byte[] bytes) {
        CRC32 crc = new CRC32();
        crc.update(bytes);
        return String.format("%08x", crc.getValue());
    }

    /**
     * The CRC-32 of a file's bytes, "" when it cannot be read. A stream, not a channel: a channel closes on an interrupt, and the thread
     * that records may be one Lucee is interrupting (a request timeout).
     */
    private static String sourceCrc(String path) {
        File file = new File(path);
        if (!file.isFile()) {
            return "";
        }
        try (InputStream in = new FileInputStream(file)) {
            return crc32(in.readAllBytes());
        } catch (IOException | SecurityException e) {
            return "";
        }
    }

    static void reset() {
        state = new State();
    }

    /**
     * How many distinct statements a capture records. A mutation run, or a server that generates code, can execute an endless
     * number of them; this bounds what the recorder holds. The one set with {@link #setMaxEntries(int)},
     * {@code -Dlucee.coverage.maxEntries} or {@code LUCEE_COVERAGE_MAX_ENTRIES}, or else heap/1000 (a tenth of the heap at a
     * nominal 100 bytes, a quarter at the measured cost), between 250 000 and 10 million. A setting above {@link #ceiling()} is the ceiling.
     */
    public static int maxEntries() {
        int configured = configuredMax;
        if (configured > 0) {
            return configured;
        }
        return AUTOMATIC_MAX;
    }

    /** The heap does not change: worked out once, since a statement that has no room asks for the budget on every hit. */
    private static final int AUTOMATIC_MAX = automaticFor(Runtime.getRuntime().maxMemory());

    /** The automatic budget for a heap: a tenth of it at a nominal 100 bytes a statement, between 250 000 and 10 million. */
    static int automaticFor(long maxMemory) {
        return (int) Math.max(250_000L, Math.min(10_000_000L, maxMemory / 10 / 100));
    }

    /**
     * The most statements a configured budget may ask for on a heap: a quarter of it at {@link #BYTES_PER_ENTRY} each, and never fewer than the
     * automatic budget's own floor of 250 000. Beyond it the recorder, which runs inside the JVM of the code under test, could leave that code
     * without memory; the automatic budget never exceeds it.
     */
    static int ceilingFor(long maxMemory) {
        return (int) Math.min(Integer.MAX_VALUE, Math.max(250_000L, maxMemory / 4 / BYTES_PER_ENTRY));
    }

    /** The most statements a budget can be set to in this JVM. */
    public static int ceiling() {
        return CEILING;
    }

    private static int clamp(int requested) {
        return clamp(requested, CEILING);
    }

    /** A budget that asks for more than the ceiling is the ceiling, and says so on stderr. */
    static int clamp(int requested, int ceiling) {
        if (requested <= ceiling) {
            return requested;
        }
        System.err.println("lucee-coverage: a budget of " + requested + " recorded statements is more than a quarter of the heap can hold (about "
            + BYTES_PER_ENTRY + " bytes each); " + ceiling + " is used. Give the JVM more heap to raise it.");
        return ceiling;
    }

    /** Statements remembered as dropped, at most: a quarter of the budget, but never fewer than this, so that a small budget is not made slow by its own size. */
    static final int MIN_DROPPED_SITES = 65_536;

    /** How many statements a capture remembers as dropped (about 100 bytes each, a quarter of the budget's counters at most, on top of them). */
    static int droppedSitesLimit() {
        return Math.max(maxEntries() / 4, MIN_DROPPED_SITES);
    }

    /** Sets the budget (0 is the automatic one; more than {@link #ceiling()} is the ceiling, with a line on stderr). It can change while recording: a lower one stops new counters, it removes none. */
    public static void setMaxEntries(int max) {
        configuredMax = clamp(Math.max(0, max));
    }

    private static int initialMax() {
        return parseMax(System.getProperty("lucee.coverage.maxEntries", System.getenv("LUCEE_COVERAGE_MAX_ENTRIES")));
    }

    /** A budget from a setting: a whole number of 0 or more (more than an int holds is the largest int), else 0 and a line on stderr. */
    static int parseMax(String value) {
        if (value == null || value.trim().isEmpty()) {
            return 0;
        }
        try {
            long parsed = Long.parseLong(value.trim());
            if (parsed >= 0) {
                return (int) Math.min(parsed, Integer.MAX_VALUE);
            }
        } catch (NumberFormatException e) {
            // reported below
        }
        System.err.println("lucee-coverage: the budget \"" + value.trim() + "\" (lucee.coverage.maxEntries or LUCEE_COVERAGE_MAX_ENTRIES) is not a whole number of statements"
            + " (0 or more); the automatic budget is used.");
        return 0;
    }
}
