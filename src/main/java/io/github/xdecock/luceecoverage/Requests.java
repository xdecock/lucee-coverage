package io.github.xdecock.luceecoverage;

import java.lang.ref.WeakReference;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Per-request counters (docs/usage.md, "Per-request coverage").
 *
 * A request is what one execution log serves: Lucee builds the log of a page context when it initialises the context and releases it when it
 * releases the context (also after an abort or a timeout), so the log is where a request's counters live. Each log holds a {@link Part}: counters
 * written by one thread only, as opaque stores, with no atomic and no structure shared with another thread on the hit path. A task the request
 * starts (cfthread, a parallel loop) runs on a page context of its own, whose log joins the request of its parent's.
 *
 * When a part ends (its log is released, or {@link #end} for an explicit request) it is folded into the global counters of its capture
 * ({@link Recorder.State}) and merged into the request's report, and the part is dropped. The global report is therefore the sum of the parts that
 * ended; {@link Coverage#stop()} folds the ones still running. A task part that is still running when its request ends is detached: the request
 * completes without it, and its counters are read where they are (by default) until it ends, a new capture starts or too many are kept (then it is
 * folded and its thread records globally). A part folds once, under a lock that a global read taken with {@link #lockRead()} also
 * takes, so a read that adds the running parts to the global counters sees each part either folded or running, never both. A count read while its
 * thread runs may be low (a thread that goes on incrementing is only missed), never too high.
 */
public final class Requests {

    private Requests() {
    }

    /** What the execution logs implement: where the part of their request is kept, and how to find the log of the parent page context. */
    public interface Holder {
        /** The part this log writes to, or null (it records into the global counters). */
        Part requestPart();

        void requestPart(Part part);

        /** The holder of the log of the page context that started this one (cfthread, a parallel loop), or null. */
        Holder parentHolder();

        /** What was so on the creating thread when this log was made, {@link Origin#here()} kept by the log. */
        default Origin origin() {
            return Origin.UNKNOWN;
        }

        /** Whether Lucee has released this log: its page context makes a new one next time, so it gets no part any more. */
        default boolean isReleased() {
            return false;
        }

        default void markReleased() {
        }

        /** Whether the page context of this log was started by another one (it may have been released, or be in use again, since). */
        default boolean isTask() {
            return parentHolder() != null;
        }
    }

    /**
     * What a log remembers of the moment it was made. Lucee makes the log of a task (cfthread, a parallel loop) on the thread that starts it, before
     * the task's page context knows its parent; by the task's first statement the parent's request may be over, and the parent page context serving
     * another one.
     */
    public static final class Origin {
        static final Origin UNKNOWN = new Origin(0, (WeakReference<Request>) null);
        /** logs and requests' parts are numbered in the order they are made; 0: not known */
        final long number;
        /**
         * The request of the part the creating thread wrote to, or null when it wrote to none. Weak: a task that has not run yet must not keep a
         * released report; a request that may still be joined is held by the table or by its parts.
         */
        volatile WeakReference<Request> request;

        private Origin(long number, WeakReference<Request> request) {
            this.number = number;
            this.request = request;
        }

        /** Call where the log is made. */
        public static Origin here() {
            Part p = on ? underScratch(current()) : null;
            return new Origin(NUMBERS.incrementAndGet(), p == null ? null : p.request.weak);
        }
    }

    private static final AtomicLong NUMBERS = new AtomicLong();

    /** A counter written by one thread (an opaque store, no fence) and read by any. */
    public static final class Cell {
        private long n;
        private static final VarHandle N;

        static {
            try {
                N = MethodHandles.lookup().findVarHandle(Cell.class, "n", long.class);
            } catch (ReflectiveOperationException e) {
                throw new ExceptionInInitializerError(e);
            }
        }

        public void inc() {
            N.setOpaque(this, (long) N.getOpaque(this) + 1L);
        }

        /** Only under the lock of the request (the merge of a part into its report). */
        void add(long v) {
            N.setOpaque(this, (long) N.getOpaque(this) + v);
        }

        public long get() {
            return (long) N.getOpaque(this);
        }
    }

    /** True when the automatic mode is on, an explicit request is open or a part of one still runs (its tasks join it): the logs look for a request only then. */
    public static volatile boolean on;
    private static volatile boolean auto = "auto".equalsIgnoreCase(System.getProperty("lucee.coverage.perRequest", System.getenv("LUCEE_COVERAGE_PER_REQUEST")));
    private static final AtomicInteger OPEN_EXPLICIT = new AtomicInteger();
    private static final AtomicInteger RUNNING = new AtomicInteger();
    private static volatile boolean liveRead;
    private static final Object REFRESH = new Object();
    private static volatile int autoGeneration = 1;
    /** Held while a request is opened: the check of the cap and the count of the new one are one step. */
    private static final Object ADMISSION = new Object();

    static {
        refresh();
    }

    /** Under a lock of its own (nothing is taken under it): the last part ending and a new one starting must not leave a stale value. */
    private static void refresh() {
        synchronized (REFRESH) {
            on = auto || OPEN_EXPLICIT.get() > 0 || RUNNING.get() > 0;
        }
    }

    /** Changes when the automatic mode is switched on: a log that could not attach before tries again. Never 0. */
    public static int autoGeneration() {
        return autoGeneration;
    }

    /** Switches the automatic mode: every request (page context without a parent request) becomes a request of its own. */
    public static void auto(boolean enabled) {
        if (enabled && !auto) {
            autoGeneration++;
        }
        auto = enabled;
        refresh();
    }

    public static boolean auto() {
        return auto;
    }

    /** Whether a global read adds the parts still running to the global counters (see {@link #lockRead()}). */
    public static void liveRead(boolean enabled) {
        liveRead = enabled;
    }

    public static boolean liveRead() {
        return liveRead;
    }

    /** Requests (and the tasks they started) whose counters are not final. Detached threads are not in it: see {@link #threadsRunning()}. */
    public static int running() {
        return Math.max(0, RUNNING.get() - DETACHED.get());
    }

    // ---- detached threads: parts that outlive their request ----------------------------------------------------------------------

    private static final AtomicInteger DETACHED = new AtomicInteger();
    private static volatile boolean withThreads = true;

    /** Threads still running whose request is over: their counters are read where they are. */
    public static int threadsRunning() {
        return DETACHED.get();
    }

    /** Whether reads, global and of a request, add what detached threads have counted so far. On by default. */
    public static void withThreads(boolean enabled) {
        withThreads = enabled;
    }

    public static boolean withThreads() {
        return withThreads;
    }

    /** Whether a global read has running parts to add. */
    public static boolean addsRunning() {
        return liveRead || (withThreads && DETACHED.get() > 0);
    }

    /** Most detached threads that keep a counter set of their own: -Dlucee.coverage.maxDetachedThreads, 256. */
    static int maxDetachedThreads() {
        return Math.max(0, intSetting("lucee.coverage.maxDetachedThreads", 256));
    }

    /**
     * Ends the counter sets of detached threads that are of an earlier capture, and the oldest ones over the cap: what such a thread runs next
     * goes to the global counters. Never call it under {@link #lockReset()} or a request's lock.
     */
    static void retireThreads() {
        if (DETACHED.get() == 0) {
            return; // start() pays nothing when no thread outlived its request
        }
        Recorder.State now = Recorder.state();
        List<Part> detached = new ArrayList<>();
        for (Part p : RUNNING_PARTS) {
            if (p.detached) {
                if (p.state != now) {
                    p.end();
                } else {
                    detached.add(p);
                }
            }
        }
        int over = detached.size() - maxDetachedThreads();
        if (over > 0) {
            detached.sort((a, b) -> Long.compare(a.number, b.number));
            detached.subList(0, over).forEach(Part::end);
        }
    }

    private static final ThreadLocal<Part> CURRENT = new ThreadLocal<>();

    /** The binding without the parts that ended: one ended from another thread (a timeout, the cap) stays in its writer's binding. */
    private static Part unwound(Part p) {
        while (p != null && p.ended) {
            p = p.prevBound;
        }
        return p;
    }

    /** The part the current thread writes to, or null. */
    public static Part current() {
        Part p = unwound(CURRENT.get());
        return p == null || p.abandoned() ? null : p;
    }

    public static String currentId() {
        Part p = current();
        return p == null ? "" : p.request.id;
    }

    // ---- limits -------------------------------------------------------------------------------------------------------------------

    /** Most statements one request records: -Dlucee.coverage.maxRequestEntries, else the smaller of maxEntries and 100 000. */
    static int maxRequestEntries() {
        String v = System.getProperty("lucee.coverage.maxRequestEntries");
        if (v != null && !v.trim().isEmpty()) {
            try {
                // no more than all the reports together may hold, or one could be dropped as soon as it is finished
                return Math.min(Recorder.maxEntries(), Math.max(1, Integer.parseInt(v.trim())));
            } catch (NumberFormatException e) {
                // the default
            }
        }
        return Math.min(Recorder.maxEntries(), 100_000);
    }

    private static int intSetting(String name, int def) {
        try {
            return Integer.parseInt(System.getProperty(name, String.valueOf(def)).trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    /** Finished reports kept until released (-Dlucee.coverage.maxRequests, 256): the oldest goes first. */
    static int maxReports() {
        return intSetting("lucee.coverage.maxRequests", 256);
    }

    /**
     * Explicit requests that may be open at once (-Dlucee.coverage.maxLiveRequests, 1024). A request ends when its page context is released, so
     * this is a safety net: over it, the oldest open explicit request is ended into the finished reports (not dropped).
     */
    static int maxLiveRequests() {
        return intSetting("lucee.coverage.maxLiveRequests", 1024);
    }

    /** Time a finished report is kept when nobody releases it (-Dlucee.coverage.requestTtl, seconds, 600). */
    static long ttlNanos() {
        return intSetting("lucee.coverage.requestTtl", 600) * 1_000_000_000L;
    }

    // ---- the lock between folds and global reads -----------------------------------------------------------------------------------

    private static final ReentrantReadWriteLock FOLD = new ReentrantReadWriteLock();

    /** Taken by a global read that adds the running parts (see {@link #liveByPath}); a part cannot fold while it is held. */
    public static void lockRead() {
        FOLD.readLock().lock();
    }

    public static void unlockRead() {
        FOLD.readLock().unlock();
    }

    /** Held by start() while it replaces the capture: a part folds into the one before or not at all, jumps included. */
    static void lockReset() {
        FOLD.writeLock().lock();
    }

    static void unlockReset() {
        FOLD.writeLock().unlock();
    }

    // ---- the part: one thread's counters ---------------------------------------------------------------------------------------------

    private static final int JUMP_CHUNK_BITS = 8;
    private static final int JUMP_CHUNK = 1 << JUMP_CHUNK_BITS;
    private static final AtomicBoolean WARNED = new AtomicBoolean();
    private static final VarHandle JUMPS = MethodHandles.arrayElementVarHandle(long[].class);

    /** The counters of one log (one page context, so one thread at a time). Everything but the maps is touched by its thread only. */
    public static final class Part {
        final Request request;
        final Recorder.State state;
        final Holder holder;
        /** see {@link Origin#number} */
        private final long number = NUMBERS.incrementAndGet();
        final Map<String, Map<Integer, Cell>> byPath = new ConcurrentHashMap<>();
        final Map<Class<?>, Map<Integer, Cell>> byPage = new ConcurrentHashMap<>();
        private HashMap<Object, HashMap<String, Site>> sites = new HashMap<>();
        private HashMap<Object, HashMap<String, Site>> droppedSites = new HashMap<>();
        private int entries;
        /** Entries {@link #forget} took back: its own field, as {@link #entries} is the writer's. Written under the request's lock. */
        private volatile int forgotten;
        private final int budget;
        final Cell overflow = new Cell();
        /** two cells a jump, in chunks of {@link #JUMP_CHUNK} jumps; the outer array is replaced (never edited in place) when it grows */
        private volatile long[][] jumps = new long[4][];
        /** Set by {@link #end} before it reads the counters: a writer on another thread stops counting jumps here. */
        private volatile boolean closing;
        private Thread owner;
        private Part prevBound;
        /** the part this one replaced in its log (an explicit request opened over another part) */
        Part prev;
        private volatile boolean folded;
        private volatile boolean ended;
        /** Set when counters were dropped under this part (see {@link #forget}): the writer then forgets the ones it remembered. */
        private volatile boolean sitesStale;
        /** Bumped when the part ends (possibly from another thread): the counters a log remembered for it are not to be used any more. */
        private volatile int epoch;
        private final boolean sink;
        /** A task part whose request is over: it stays in {@link #RUNNING_PARTS}, in {@code request.detached} and no longer in {@code request.live}. */
        private volatile boolean detached;
        /** A scratch part ({@link Requests#scratch}): never folded into a capture, not counted as running, not in any list. */
        private final boolean scratch;

        /** The thread of this part started a new capture while bound to it: see {@link #reset}. Written and read by that thread only. */
        private boolean abandoned;

        /** Whether this part is of a capture its thread has left: its log records into the new one, and the thread is in no request. */
        public boolean abandoned() {
            return abandoned && !scratch;
        }

        private Part(Request request, Holder holder, boolean sink) {
            this(request, holder, sink, false);
        }

        private Part(Request request, Holder holder, boolean sink, boolean scratch) {
            this.scratch = scratch;
            this.folded = scratch; // nothing to fold
            this.request = request;
            this.state = request.state;
            this.holder = holder;
            this.sink = sink;
            this.budget = maxRequestEntries();
        }

        private static final class Site {
            final int position;
            final Cell cell;

            Site(int position, Cell cell) {
                this.position = position;
                this.cell = cell;
            }
        }

        /** See {@code epoch}: read by the log of this part before it uses a counter it remembered. */
        public int epoch() {
            return epoch;
        }

        /** Whether the cell is the one that counts what has no room: a log never remembers it. */
        boolean isOverflow(Cell cell) {
            return cell == overflow;
        }

        /** Call before every event: binds the part to the thread that writes (the jump probes find their part through it). */
        public void touch() {
            if (owner != Thread.currentThread()) {
                bind();
            }
        }

        private void bind() {
            owner = Thread.currentThread();
            Part current = CURRENT.get();
            if (current != this) {
                prevBound = unwound(current);
                CURRENT.set(this);
            }
        }

        private void unbind() {
            if (CURRENT.get() == this) { // else the writer is another thread, or wrote elsewhere since: current() skips an ended part
                CURRENT.set(prevBound);
                prevBound = null;
                owner = null;
            }
        }

        /** The counter already worked out for a statement, or null the first time it is seen. */
        public Cell site(Object template, String id, int position) {
            if (id == null) {
                return null;
            }
            if (sitesStale) {
                sitesStale = false;
                sites.clear();
                droppedSites.clear();
            }
            HashMap<String, Site> ids = sites.get(template);
            Site s = ids == null ? null : ids.get(id);
            if (s == null && held() >= budget) {
                ids = droppedSites.get(template);
                s = ids == null ? null : ids.get(id);
            }
            return s != null && s.position == position ? s.cell : null;
        }

        public void cache(Object template, String id, int position, Cell cell) {
            if (id == null) {
                return;
            }
            if (cell == overflow) {
                int size = 0;
                for (HashMap<String, Site> m : droppedSites.values()) {
                    size += m.size();
                }
                if (size >= Recorder.droppedSitesLimit()) {
                    droppedSites.clear();
                }
                droppedSites.computeIfAbsent(template, t -> new HashMap<>()).put(id, new Site(position, cell));
            } else {
                sites.computeIfAbsent(template, t -> new HashMap<>()).put(id, new Site(position, cell));
            }
        }

        public Cell cell(String canonicalPath, int position) {
            return cell(byPath, canonicalPath, position);
        }

        public Cell cell(Class<?> pageClass, int position) {
            return cell(byPage, pageClass, position);
        }

        private <K> Cell cell(Map<K, Map<Integer, Cell>> by, K key, int position) {
            Map<Integer, Cell> m = by.get(key);
            Cell c = m == null ? null : m.get(position);
            if (c != null) {
                return c;
            }
            if (held() >= budget) {
                warnFull();
                return overflow;
            }
            if (m == null) {
                m = by.computeIfAbsent(key, k -> new ConcurrentHashMap<>());
            }
            c = new Cell();
            m.put(position, c);
            entries++;
            return c;
        }

        private void warnFull() {
            if (WARNED.compareAndSet(false, true)) {
                System.err.println("lucee-coverage: a request recorded " + budget + " statements, the most one request keeps; the hits of the others are counted as dropped for it."
                    + " Raise it with -Dlucee.coverage.maxRequestEntries=<n>.");
            }
        }

        /** Counts a jump of an {@code =expressions} page; false when this part is over (the probe counts it globally then). */
        public boolean jump(int id, boolean taken) {
            if (isEnded()) {
                return false; // counted globally from now on
            }
            addJump(id, taken, 1L, true);
            return true;
        }

        private void addJump(int id, boolean taken, long n, boolean writerOnly) {
            long[][] all = jumps;
            int chunk = id >>> JUMP_CHUNK_BITS;
            if (chunk >= all.length) {
                all = java.util.Arrays.copyOf(all, Math.max(chunk + 1, all.length * 2));
                jumps = all;
            }
            long[] cells = all[chunk];
            if (cells == null) {
                cells = new long[JUMP_CHUNK * 2];
                all[chunk] = cells;
            }
            int cell = ((id & (JUMP_CHUNK - 1)) << 1) | (taken ? 1 : 0);
            JUMPS.setOpaque(cells, cell, (long) JUMPS.getOpaque(cells, cell) + n);
        }

        long jumpCount(int id, boolean taken) {
            long[][] all = jumps;
            int chunk = id >>> JUMP_CHUNK_BITS;
            if (chunk >= all.length || all[chunk] == null) {
                return 0;
            }
            return (long) JUMPS.getOpaque(all[chunk], ((id & (JUMP_CHUNK - 1)) << 1) | (taken ? 1 : 0));
        }

        /** Counters this part holds, what its budget is about. */
        int held() {
            return entries - forgotten;
        }

        long dropped() {
            return overflow.get();
        }

        /** Over, or about to be: a writer on another thread than the one ending it stops counting here before the counters are read. */
        boolean isEnded() {
            return closing || ended;
        }

        public boolean isScratch() {
            return scratch;
        }

        /**
         * Adds this part's counters to the global ones of its capture, once, under the write lock (a global read that adds the running parts holds the
         * read lock, so it sees this part folded or running, not both). A part that goes on counting afterwards is only missed.
         */
        void foldIntoGlobal() {
            if (sink || folded) {
                return;
            }
            FOLD.writeLock().lock();
            try {
                if (folded) {
                    return;
                }
                for (Map.Entry<String, Map<Integer, Cell>> e : byPath.entrySet()) {
                    for (Map.Entry<Integer, Cell> c : e.getValue().entrySet()) {
                        long n = c.getValue().get();
                        if (n > 0) {
                            state.counter(e.getKey(), c.getKey()).add(n);
                        }
                    }
                }
                for (Map.Entry<Class<?>, Map<Integer, Cell>> e : byPage.entrySet()) {
                    for (Map.Entry<Integer, Cell> c : e.getValue().entrySet()) {
                        long n = c.getValue().get();
                        if (n > 0) {
                            state.counter(e.getKey(), c.getKey()).add(n);
                        }
                    }
                }
                state.addDropped(overflow.get());
                // the jump cells are the JVM's, not the capture's: a part of an earlier capture must not leak into this one
                if (state == Recorder.state()) {
                    try {
                        io.github.xdecock.luceecoverage.agent.Probes.fold(this);
                    } catch (NoClassDefFoundError e) {
                        // the bundle mode has no agent, so no jumps
                    }
                }
                folded = true;
            } finally {
                FOLD.writeLock().unlock();
            }
        }

        private void clear() {
            byPath.clear();
            byPage.clear();
            jumps = new long[4][];
            entries = 0;
            forgotten = 0;
            kept = null;
        }

        /** Hands every non-zero jump cell to the sink. */
        public void forEachJump(JumpSink out) {
            long[][] all = jumps;
            for (int chunk = 0; chunk < all.length; chunk++) {
                long[] cells = all[chunk];
                if (cells == null) {
                    continue;
                }
                for (int i = 0; i < cells.length; i++) {
                    long n = (long) JUMPS.getOpaque(cells, i);
                    if (n > 0) {
                        out.accept((chunk << JUMP_CHUNK_BITS) + (i >> 1), (i & 1) == 1, n);
                    }
                }
            }
        }

        /**
         * The report only: what it holds in {@link StatementKey} order, built the first time a part brings a statement it has no room for, and
         * dropped when {@link #forget} takes counters out. Under the request's lock.
         */
        private TreeSet<StatementKey> kept;

        /**
         * The report only, under the request's lock: adds what a part counted for one statement. Over the budget the report keeps the statements
         * that come first in {@link StatementKey} order and counts the hits of the others as dropped, so that what it holds does not depend on the
         * order in which the parts ended: the last kept key only moves down, so a statement among the first of all of them was never turned away.
         */
        private <K> void absorb(Map<K, Map<Integer, Cell>> by, K key, int position, long n) {
            Map<Integer, Cell> m = by.get(key);
            Cell c = m == null ? null : m.get(position);
            if (c != null) {
                c.add(n);
                return;
            }
            if (held() >= budget) {
                warnFull();
                if (kept == null) {
                    kept = new TreeSet<>();
                    byPath.forEach((k, v) -> v.keySet().forEach(o -> kept.add(new StatementKey(k, o))));
                    byPage.forEach((k, v) -> v.keySet().forEach(o -> kept.add(new StatementKey(k, o))));
                }
                if (new StatementKey(key, position).compareTo(kept.last()) > 0) {
                    overflow.add(n);
                    return;
                }
                StatementKey last = kept.pollLast();
                overflow.add(remove(last));
            }
            cell(by, key, position).add(n);
            if (kept != null) {
                kept.add(new StatementKey(key, position));
            }
        }

        private long remove(StatementKey k) {
            Map<?, Map<Integer, Cell>> by = k.key instanceof String ? byPath : byPage;
            Map<Integer, Cell> m = by.get(k.key);
            Cell gone = m.remove(k.position);
            if (m.isEmpty()) {
                by.remove(k.key);
            }
            entries--;
            return gone.get();
        }

        /** The request's report absorbs this part (under the request's lock), so the part can be dropped. */
        private void mergeInto(Part report) {
            for (Map.Entry<String, Map<Integer, Cell>> e : byPath.entrySet()) {
                for (Map.Entry<Integer, Cell> c : e.getValue().entrySet()) {
                    report.absorb(report.byPath, e.getKey(), c.getKey(), c.getValue().get());
                }
            }
            for (Map.Entry<Class<?>, Map<Integer, Cell>> e : byPage.entrySet()) {
                for (Map.Entry<Integer, Cell> c : e.getValue().entrySet()) {
                    report.absorb(report.byPage, e.getKey(), c.getKey(), c.getValue().get());
                }
            }
            report.overflow.add(overflow.get());
            forEachJump((id, taken, n) -> report.addJump(id, taken, n, false));
        }

        /** Ends the part: global fold, merge into the report, caches dropped. Safe to call twice, and from another thread than the writer (a timeout). */
        void end() {
            if (scratch) {
                // no fold, no report, no RUNNING: the log releasing a scratch part that was not closed ends here too
                synchronized (request) {
                    if (ended) {
                        return;
                    }
                    sites = new HashMap<>();
                    droppedSites = new HashMap<>();
                    epoch++;
                    ended = true;
                }
                unbind();
                closedScratch();
                return;
            }
            boolean last = false;
            boolean detaching = false;
            synchronized (request) {
                if (ended) {
                    return;
                }
                closing = true; // before the counters are read, or what the writer counts until ended is in neither (see isEnded())
                foldIntoGlobal();
                if (!request.released) { // a released report is read by nobody
                    mergeInto(request.report);
                }
                RUNNING_PARTS.remove(this);
                if (detached) {
                    request.detached.remove(this);
                    request.merges++;
                    DETACHED.decrementAndGet();
                } else {
                    request.live.remove(this);
                }
                if (this == request.root) { // the request is over: it waits for none of the tasks still running
                    for (Part p : request.live) {
                        request.detach(p);
                        detaching = true;
                    }
                    request.live.clear();
                }
                if (request.live.isEmpty() && request.endedAt == 0) {
                    request.endedAt = System.nanoTime(); // the last part: under the lock, so no task joins from here on
                    request.report.kept = null; // no part left to merge
                    last = true;
                }
                if (request.unretained && request.detached.isEmpty()) { // its thread ended: from now on a finished report like any other
                    request.unretained = false;
                    request.endedAt = System.nanoTime(); // its time to live starts here
                    request.report.kept = null;
                    last = true;
                }
                sites = new HashMap<>();
                droppedSites = new HashMap<>();
                epoch++; // before ended: the single writer of this field (end is under the request's lock)
                ended = true;
            }
            unbind();
            RUNNING.decrementAndGet();
            refresh();
            if (last) {
                request.finished();
            }
            if (detaching) {
                retireThreads();
            }
        }
    }

    /**
     * A statement of a report, in an order that does not depend on the run: those kept by path first, by path and offset, then those kept by page
     * class, by class name, class directory (one per mapping) and offset. Only two compilations of one file fall through to the identity hash.
     */
    private static final class StatementKey implements Comparable<StatementKey> {
        final Object key;
        final int position;

        StatementKey(Object key, int position) {
            this.key = key;
            this.position = position;
        }

        @Override
        public int compareTo(StatementKey o) {
            int c = Boolean.compare(key instanceof Class, o.key instanceof Class);
            if (c == 0 && key != o.key) {
                if (key instanceof String) {
                    c = ((String) key).compareTo((String) o.key);
                } else {
                    Class<?> one = (Class<?>) key;
                    Class<?> other = (Class<?>) o.key;
                    c = one.getName().compareTo(other.getName());
                    if (c == 0) {
                        c = String.valueOf(StatementLog.classDirectory(one.getClassLoader()))
                            .compareTo(String.valueOf(StatementLog.classDirectory(other.getClassLoader())));
                    }
                    if (c == 0) {
                        c = Integer.compare(System.identityHashCode(one), System.identityHashCode(other));
                    }
                }
            }
            return c != 0 ? c : Integer.compare(position, o.position);
        }
    }

    /** Receives the non-zero jump cells of a part. */
    public interface JumpSink {
        void accept(int id, boolean taken, long count);
    }

    // ---- the request -----------------------------------------------------------------------------------------------------------------

    static final class Request {
        final String id;
        final long seq = SEQ.incrementAndGet();
        /** The one reference that every {@link Origin} of this request shares. */
        final WeakReference<Request> weak = new WeakReference<>(this);
        /** A request of a thread that no request started: not among the finished reports until that thread ends. Under this request's lock. */
        private boolean unretained;
        final Recorder.State state;
        final boolean automatic;
        /** The files the request recorded -> their source as the capture had it then: what its figures belong to (see {@link #forget}). */
        final Map<String, Recorder.State.Source> sources = new ConcurrentHashMap<>();
        /** what the parts that ended added up to */
        final Part report;
        final Set<Part> live = ConcurrentHashMap.newKeySet();
        /** Parts of tasks still running after the request ended. */
        final Set<Part> detached = ConcurrentHashMap.newKeySet();
        /** Bumped each time a detached part is merged into the report (under this request's lock). */
        private volatile int merges;
        volatile Part root;
        volatile long endedAt;
        volatile boolean released;
        /** release() was called while the request was open: no report is kept. */
        volatile boolean releaseWanted;
        private boolean counted;

        Request(String id, boolean automatic) {
            this.id = id;
            this.state = Recorder.state();
            this.automatic = automatic;
            this.report = new Part(this, null, true);
        }

        private void detach(Part p) {
            p.detached = true;
            detached.add(p);
            DETACHED.incrementAndGet();
        }

        /** No lock, a statement is on its way: a release that runs meanwhile is seen after the put, and the entry is taken back. */
        void noteSource(String path, Recorder.State.Source source) {
            sources.putIfAbsent(path, source);
            if (released) {
                sources.clear();
            }
        }

        /** A part for a task of a request that is over, or null when its report is gone. */
        synchronized Part newDetachedPart(Holder holder) {
            if (released || state != Recorder.state()) {
                return null;
            }
            Part p = new Part(this, holder, false);
            RUNNING.incrementAndGet(); // before detach(): running() is RUNNING - DETACHED and must not dip meanwhile
            detach(p);
            RUNNING_PARTS.add(p);
            refresh();
            return p;
        }

        /** A part for a log, or null: the request is over. */
        synchronized Part newPart(Holder holder) {
            if (endedAt != 0) {
                return null;
            }
            Part p = new Part(this, holder, false);
            live.add(p);
            RUNNING_PARTS.add(p);
            RUNNING.incrementAndGet();
            refresh();
            if (root == null) {
                root = p;
            }
            return p;
        }

        /** Whether the request's own part has not ended: its tasks may go on after it. */
        boolean isOpen() {
            Part r = root;
            return isLive() && (r == null || !r.isEnded());
        }

        void markCounted() {
            counted = true;
        }

        /** Once, when the last of the request's parts (its own and its tasks') has ended. */
        void finished() {
            if (counted) {
                counted = false;
                OPEN_EXPLICIT.decrementAndGet();
                refresh();
            }
            retain(this);
        }

        boolean isLive() {
            return endedAt == 0;
        }
    }

    private static final Map<String, Request> REQUESTS = new ConcurrentHashMap<>();
    /** Every part that has not ended, whether or not its request is still in the table (released, or its id used again): a global read needs them all. */
    private static final Set<Part> RUNNING_PARTS = ConcurrentHashMap.newKeySet();
    /** The finished, unreleased reports, oldest first. */
    private static final ConcurrentLinkedDeque<Request> ENDED = new ConcurrentLinkedDeque<>();
    private static final AtomicLong AUTO_IDS = new AtomicLong();
    private static final AtomicLong SEQ = new AtomicLong();

    /** Ends the oldest open explicit request (the safety net of {@link #maxLiveRequests()}): its report is kept like an ended one. */
    private static void endOldestLive() {
        Request oldest = null;
        int open = 0;
        for (Request r : REQUESTS.values()) {
            if (!r.automatic && r.isOpen() && r.root != null) {
                open++;
                if (oldest == null || r.seq < oldest.seq) {
                    oldest = r;
                }
            }
        }
        if (oldest != null && open >= maxLiveRequests()) { // the ones that only wait for their tasks are not open
            end(oldest.id); // as endRequest from another thread does: the log gets its earlier part back, the report is folded and retained
        }
    }

    private static synchronized void retain(Request r) {
        synchronized (r) { // against release() and begin() taking it out between the look and the addition
            if (REQUESTS.get(r.id) != r) {
                return; // released meanwhile, or a capture ago
            }
            if (r.releaseWanted) {
                drop(r);
                return;
            }
            ENDED.addLast(r);
        }
        evict();
    }

    /** Releases the oldest finished reports over the count, the entry budget or their time to live: also before a read, so that one expires on time. */
    private static synchronized void evict() {
        long now = System.nanoTime();
        long ttl = ttlNanos();
        long cap = Recorder.maxEntries();
        long entries = 0;
        for (Request e : ENDED) {
            entries += e.report.held();
        }
        int count = ENDED.size();
        int max = maxReports();
        Request oldest;
        while ((oldest = ENDED.peekFirst()) != null && (count > max || entries > cap || now - oldest.endedAt > ttl)) {
            ENDED.pollFirst();
            REQUESTS.remove(oldest.id, oldest);
            count--;
            entries -= oldest.report.held(); // before it is let go of: a cleared report holds nothing
            forgetReport(oldest);
        }
    }

    private static Request newAuto() {
        while (true) {
            String id = "auto-" + AUTO_IDS.incrementAndGet();
            Request r = new Request(id, true);
            if (REQUESTS.putIfAbsent(id, r) == null) {
                if (r.state == Recorder.state()) {
                    return r;
                }
                REQUESTS.remove(id, r); // start() ran between the two: it would be listed by the capture that does not get its hits
            }
        }
    }

    // ---- attaching a log to a request ----------------------------------------------------------------------------------------------

    /**
     * The part for a log that has none yet: the one of its parent's request when a request started this task, else a new automatic request when
     * the automatic mode is on, else null (the log records globally). Called once per log, on its first event.
     */
    public static Part attach(Holder h) {
        Part p = attach(h, true);
        if (p != null && p.detached && DETACHED.get() > maxDetachedThreads()) {
            retireThreads();
        }
        return p;
    }

    /**
     * Under the holder's lock: a log gets one part, though the tasks of a page context whose log has none yet attach it too, each from its own
     * thread (a task then takes its parent's lock under its own: always upwards, so no cycle). {@code own} is false for such a parent, whose part
     * is not the calling thread's to write: its own thread binds it at its first event.
     */
    private static Part attach(Holder h, boolean own) {
        synchronized (h) {
            Part p = h.requestPart();
            if (p != null) {
                return p;
            }
            if (h.isReleased()) {
                return null; // a task looking for the request of its parent: nothing would ever end a part given to it now
            }
            Origin origin = h.origin();
            WeakReference<Request> from = origin.request;
            boolean spawned = from != null && h.isTask();
            Request r = spawned ? from.get() : requestOfParent(h, origin); // a collected one was released: as if refused
            if (r != null && r.state != Recorder.state()) {
                r = null;
            }
            if (spawned && r != null && !r.isLive()) { // a task whose request is over: a counter set of its own, null when the report is gone
                p = r.newDetachedPart(h);
            } else {
                if (r == null && !auto && own && !h.isTask()) {
                    r = explicitRequestAround(origin);
                }
                if (r == null) {
                    if (!auto) {
                        return null;
                    }
                    r = h.isTask() ? newBackground() : newAuto();
                }
                p = r.newPart(h);
                if (p == null && h.isTask()) {
                    p = r.newDetachedPart(h); // a background one, or the parent's request ended meanwhile
                }
                if (p == null) {
                    if (!auto) {
                        return null;
                    }
                    p = h.isTask() ? newBackground().newDetachedPart(h) : newAuto().newPart(h);
                }
            }
            if (p != null) {
                origin.request = null;
                h.requestPart(p);
                if (own) {
                    p.bind();
                }
            }
            return p;
        }
    }

    /**
     * The request of a thread that no request started, in the automatic mode (begun outside any request, or before the mode was on): over from
     * the start, so that the thread is a detached one, which a global read counts and a new capture retires, rather than a request that runs
     * for as long as the thread does.
     */
    private static Request newBackground() {
        Request r = newAuto();
        r.endedAt = System.nanoTime();
        r.unretained = true; // retained when its thread ends: while it runs it takes no finished report's place, nor expires
        return r;
    }

    /** For a task whose creating thread had no part: the request of the parent's log, which may get its part only now; or null. */
    private static Request requestOfParent(Holder h, Origin origin) {
        Holder parent = h.parentHolder();
        // a log made after this one is not the parent's: that page context was released and serves something else now
        if (parent == null || parent == h || (origin.number != 0 && parent.origin().number > origin.number)) {
            return null;
        }
        Part pp = parent.requestPart();
        if (pp == null && auto) {
            pp = attach(parent, false);
        }
        pp = underScratch(pp); // a probe of ours is running there: the task is of the request under it, never of the discarded one
        // an explicit request begun after the task was started is not the one the task began in
        if (pp == null || pp.isEnded() || (origin.number != 0 && !pp.request.automatic && pp.number > origin.number)) {
            return null;
        }
        return pp.request;
    }

    /** The part, or the one under the scratch parts of our own probes: what a task, or a log made meanwhile, belongs to. */
    private static Part underScratch(Part p) {
        while (p != null && p.isScratch()) {
            p = p.prev;
        }
        return p;
    }

    /**
     * The explicit request a page context was made in and runs in, on one thread, or null. With the automatic mode off, what cfinternalRequest starts
     * is part of it: the jumps of its pages already go to the thread's part, so its statements must too. A log made before the request (the page
     * context a request was ended on, say) is not: it records globally.
     */
    private static Request explicitRequestAround(Origin origin) {
        Part p = underScratch(current());
        return p == null || p.request.automatic || origin.request == null || origin.request.get() != p.request ? null : p.request;
    }

    // ---- explicit requests ---------------------------------------------------------------------------------------------------------

    /** The holder of a page context's log, by reflection on its (public) members; null when there is none. */
    public static Holder holderOf(Object pageContext) {
        if (pageContext == null) {
            return null;
        }
        Object log = null;
        try {
            Method m = pageContext.getClass().getMethod("getExecutionLog");
            log = m.invoke(pageContext);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            // an engine before 7.1 has no getter: its field. LinkageError: getMethod() reads every method of the class, and Lucee 7.0.0.294
            // to 7.0.0.297 on Tomcat 11 declare one whose type is not there (jakarta.servlet.jsp.el.ExpressionEvaluator)
            for (Class<?> c = pageContext.getClass(); c != null && log == null; c = c.getSuperclass()) {
                try {
                    Field f = c.getDeclaredField("execLog");
                    f.setAccessible(true);
                    log = f.get(pageContext);
                    break;
                } catch (ReflectiveOperationException | RuntimeException e2) {
                    // the next class up
                }
            }
        }
        if (log == null) {
            return null;
        }
        if (log instanceof Holder) {
            return (Holder) log;
        }
        if (Proxy.isProxyClass(log.getClass())) {
            Object h = Proxy.getInvocationHandler(log);
            return h instanceof Holder ? (Holder) h : null;
        }
        return null;
    }

    /** The page context that started this one, or null (by name: this class links nothing of Lucee). */
    public static Object parentOf(Object pageContext) {
        try {
            return pageContext.getClass().getMethod("getParentPageContext").invoke(pageContext);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        } catch (LinkageError e) {
            // the same builds as in holderOf: the field the getter returns
            try {
                Field f = pageContext.getClass().getDeclaredField("parent");
                f.setAccessible(true);
                return f.get(pageContext);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e2) {
                return null;
            }
        }
    }

    /**
     * Opens the explicit request {@code id} on the page context's log: what it records from now on goes to the request, and to the global counters
     * when the request ends. Call it, and {@link #end}, on the thread of the request.
     *
     * @throws IllegalStateException when a request that has not ended uses the id, or the page context has no execution log
     */
    public static void begin(String id, Object pageContext) {
        if (id == null || id.isEmpty()) {
            throw new IllegalArgumentException("a request id is needed");
        }
        Holder holder = holderOf(pageContext);
        if (holder == null) {
            Part current = CURRENT.get();
            holder = current == null ? null : current.holder;
        }
        if (holder == null) {
            throw new IllegalStateException("no execution log on this page context: is the agent (or the bundle's log) active, and does the engine give the log of a page context?");
        }
        synchronized (ADMISSION) { // one at a time, or several could pass the cap together
            Request taken = REQUESTS.get(id);
            if (taken != null && taken.isOpen()) { // before the cap: a call that is refused must not end anyone's request
                throw new IllegalStateException("the request " + id + " is not ended");
            }
            if (holder.isReleased()) { // before the cap too
                throw released();
            }
            if (OPEN_EXPLICIT.get() >= maxLiveRequests()) {
                endOldestLive();
            }
            synchronized (holder) { // a task may be attaching this log too, see attach()
                if (holder.isReleased()) { // the one this thread last wrote with, released from another thread: nothing would end its part
                    throw released();
                }
                Request r;
                while (true) {
                    r = new Request(id, false);
                    Request old = REQUESTS.putIfAbsent(id, r);
                    if (old == null) {
                        if (r.state == Recorder.state()) {
                            break;
                        }
                        REQUESTS.remove(id, r); // start() ran meanwhile, as in newAuto()
                        continue;
                    }
                    synchronized (old) { // against retain(), as in release()
                        if (old.isOpen()) {
                            throw new IllegalStateException("the request " + id + " is not ended");
                        }
                        drop(old); // its report goes too, or a thread that outlives it would go on feeding it
                    }
                }
                r.markCounted();
                OPEN_EXPLICIT.incrementAndGet();
                refresh();
                Part p = r.newPart(holder);
                p.prev = holder.requestPart();
                holder.requestPart(p);
                p.bind();
            }
        }
    }

    private static IllegalStateException released() {
        return new IllegalStateException("no execution log on this page context: Lucee released it");
    }

    // ---- scratch requests: a probe of ours that must leave no trace ---------------------------------------------------------------

    private static final AtomicInteger OPEN_SCRATCH = new AtomicInteger();

    /** Makes the count and the gate change together: a last close must not shut the gate on a scratch being opened. Taken last, nothing under it. */
    private static final Object SCRATCH_GATE = new Object();

    private static void openedScratch() {
        synchronized (SCRATCH_GATE) {
            OPEN_SCRATCH.incrementAndGet();
            Recorder.scratch = true;
        }
    }

    private static void closedScratch() {
        synchronized (SCRATCH_GATE) {
            if (OPEN_SCRATCH.decrementAndGet() <= 0) {
                Recorder.scratch = false;
            }
        }
    }

    /** How many scratch requests are open (for the tests). */
    static int scratchOpen() {
        return OPEN_SCRATCH.get();
    }

    /**
     * A request that is discarded: what the calling thread's log records from now on goes to a part of its own, recorded even when no capture is
     * (the log is gated by {@link Recorder#scratch}, and by the part, not by {@link Recorder#active}), and is read back with {@link Scratch#view()}.
     * It is nowhere else: not in the table of requests ({@link #ids()}, {@link #view(String)}), so no id of the user's can meet it; not folded
     * into the capture's counters or jumps when it closes, nor by {@code stop()} ({@link #foldRunning}); not in the global reads that add the
     * running requests ({@link #unfolded}); not counted by {@link #running()} nor by the open explicit requests ({@link #on} is untouched); not
     * kept among the finished reports (no cap, no TTL). Other threads are untouched: they record into the capture as they did, or nothing.
     * A thread this one starts (cfthread) is not part of it. Close it on the thread that opened it.
     *
     * @throws IllegalStateException when the page context has no execution log
     */
    public static Scratch scratch(Object pageContext) {
        Holder holder = holderOf(pageContext);
        if (holder == null) {
            throw new IllegalStateException("no execution log on this page context: is the agent (or the bundle's log) active?");
        }
        synchronized (holder) { // as begin(): a task may be attaching this log, and a released one is given nothing
            if (holder.isReleased()) {
                throw released();
            }
            Request r = new Request("scratch", false);
            Part p = new Part(r, holder, false, true);
            r.live.add(p);
            p.prev = holder.requestPart();
            openedScratch();
            holder.requestPart(p);
            p.bind();
            return new Scratch(r, p, holder);
        }
    }

    /** An open scratch request: read it, then close it. */
    public static final class Scratch implements AutoCloseable {
        private final Request request;
        private final Part part;
        private final Holder holder;

        private Scratch(Request request, Part part, Holder holder) {
            this.request = request;
            this.part = part;
            this.holder = holder;
        }

        /** The counters it recorded, in the shapes of a request's view (still readable after {@link #close}). */
        public View view() {
            return new View(request);
        }

        @Override
        public void close() {
            boolean writing;
            synchronized (holder) {
                writing = holder.requestPart() == part; // as end(): restore only what this part had taken over
                if (writing) {
                    holder.requestPart(unended(part.prev));
                }
            }
            part.end();
            Part back = unended(part.prev);
            if (writing && back != null && Thread.currentThread() == back.owner) {
                CURRENT.set(back);
            }
        }
    }

    /** Ends an explicit request: false when the id is unknown (never begun, released, expired). The report stays until {@link #release}. */
    public static boolean end(String id) {
        Request r = REQUESTS.get(id);
        if (r == null) {
            return false;
        }
        if (r.automatic) {
            return true; // known; Lucee ends it, with the page context, not this call
        }
        Part root = r.root;
        if (root != null) {
            Holder h = root.holder;
            // the log goes back to the part it had only when it was still writing to this request, and this thread's probes only when they were: a
            // request ended already, or one with a later request open on top of it, leaves both where they are
            boolean writing = false;
            boolean bound = false;
            if (h != null) {
                synchronized (h) {
                    writing = h.requestPart() == root;
                    bound = writing && CURRENT.get() == root;
                    if (writing) {
                        h.requestPart(unended(root.prev));
                    }
                }
            }
            root.end();
            Part back = unended(root.prev);
            if (bound && back != null && Thread.currentThread() == back.owner) {
                CURRENT.set(back);
            }
        }
        return true;
    }

    /** The first of a part and the ones it replaced that has not ended (one can be ended from under a later one: the cap on open requests), or null. */
    static Part unended(Part p) {
        while (p != null && p.isEnded()) {
            p = p.prev;
        }
        return p;
    }

    /**
     * Frees the report of an id (and everything it holds). Unknown ids are ignored. A request that is still open keeps its id, so that no other
     * one takes it over, and is let go when it is over.
     */
    public static void release(String id) {
        synchronized (ADMISSION) { // or begin() could put a new request under the id between the look and the removal
            Request r = REQUESTS.get(id);
            if (r == null) {
                return;
            }
            synchronized (r) { // against the end of its last part, which would retain it
                if (r.isOpen()) {
                    r.releaseWanted = true;
                    return;
                }
                drop(r);
            }
        }
    }

    private static void drop(Request r) {
        REQUESTS.remove(r.id, r);
        forgetReport(r);
        ENDED.remove(r);
    }

    /** The report is released: a thread that outlives its request must not keep it (its own counters go on). */
    private static void forgetReport(Request r) {
        synchronized (r) {
            r.released = true;
            if (!r.detached.isEmpty()) {
                r.report.clear();
                r.sources.clear();
                r.root = null; // released: nothing asks for it any more
            }
        }
    }

    /** What a log does when Lucee releases it: the parts it holds end, whether the request ended well, was aborted, or timed out. */
    public static void released(Holder h) {
        Part p;
        synchronized (h) { // against a task attaching this log: it sees the part, or that there is none to be had
            h.markReleased();
            p = h.requestPart();
            h.requestPart(null);
        }
        while (p != null) {
            Part prev = p.prev;
            p.end();
            p = prev;
        }
    }

    /** Folds the parts still running into the global counters (what {@link Coverage#stop()} does): they keep their report and go on. */
    static void foldRunning() {
        for (Part p : RUNNING_PARTS) {
            p.foldIntoGlobal();
        }
    }

    /**
     * A file of this capture was compiled again (recompile()): the running parts and the reports drop what they hold for it, as the global counters
     * do, so that a part ending later does not bring the old figures back.
     */
    static void forget(Recorder.State state, String canonicalPath, java.util.Collection<Class<?>> pageClasses) {
        for (Part p : RUNNING_PARTS) {
            forget(p, state, canonicalPath, pageClasses);
        }
        for (Request r : REQUESTS.values()) {
            forget(r.report, state, canonicalPath, pageClasses);
        }
    }

    private static void forget(Part p, Recorder.State state, String canonicalPath, java.util.Collection<Class<?>> pageClasses) {
        if (p.state != state) {
            return;
        }
        synchronized (p.request) {
            FOLD.writeLock().lock();
            try {
                Map<Integer, Cell> removed = p.byPath.remove(canonicalPath);
                int freed = removed == null ? 0 : removed.size();
                for (Class<?> pageClass : pageClasses) {
                    removed = p.byPage.remove(pageClass);
                    freed += removed == null ? 0 : removed.size();
                }
                p.request.sources.remove(canonicalPath); // the CRC-32 of figures that are gone: a later run notes its own
                p.forgotten += freed;
                p.kept = null;
                p.sitesStale = true;
                p.epoch++; // and the logs theirs (written under the request's lock, as in end())
            } finally {
                FOLD.writeLock().unlock();
            }
        }
    }

    /**
     * A new capture: the reports of the earlier one are forgotten; requests still running go on writing to the capture they began in.
     *
     * @return the requests forgotten, for {@link #forgetReports}: not under {@link #lockReset}, a request's lock is taken before that one
     */
    static List<Request> reset() {
        // the calling thread's own parts are the earlier capture's: its logs stop writing to them, as its jumps do
        for (Part p = CURRENT.get(); p != null && !p.abandoned; p = p.prevBound) {
            p.abandoned = true;
        }
        CURRENT.remove(); // the calling thread's own binding: a log that was never released must not carry the earlier capture on
        List<Request> earlier = new ArrayList<>(REQUESTS.values());
        REQUESTS.clear();
        ENDED.clear();
        return earlier;
    }

    /** Releases the reports of an earlier capture: a thread that outlives its request must not keep them. */
    static void forgetReports(List<Request> earlier) {
        for (Request r : earlier) {
            synchronized (r) {
                r.released = true;
                r.report.clear();
                r.sources.clear();
                if (r.endedAt != 0) {
                    r.root = null; // over: an open request still needs its root, to let go of its tasks when it ends
                }
            }
        }
    }

    public static List<String> ids() {
        evict();
        List<String> ids = new ArrayList<>(REQUESTS.keySet());
        Collections.sort(ids);
        return ids;
    }

    // ---- running parts, for a global read that adds them (hold lockRead()) ------------------------------------------------------

    private static List<Part> unfolded() {
        List<Part> out = new ArrayList<>();
        Recorder.State now = Recorder.state();
        for (Part p : RUNNING_PARTS) {
            if (!p.folded && p.state == now && (liveRead || (withThreads && p.detached))) {
                out.add(p);
            }
        }
        return out;
    }

    /** What the running parts hold for a file: add it to the global figures while holding {@link #lockRead()}. */
    public static Map<Integer, Long> liveByPath(String canonicalPath) {
        Map<Integer, Long> out = new TreeMap<>();
        for (Part p : unfolded()) {
            Map<Integer, Cell> m = p.byPath.get(canonicalPath);
            if (m != null) {
                m.forEach((o, c) -> out.merge(o, c.get(), Long::sum));
            }
        }
        return out;
    }

    public static Map<Integer, Long> liveByPage(Class<?> pageClass) {
        Map<Integer, Long> out = new TreeMap<>();
        for (Part p : unfolded()) {
            Map<Integer, Cell> m = p.byPage.get(pageClass);
            if (m != null) {
                m.forEach((o, c) -> out.merge(o, c.get(), Long::sum));
            }
        }
        return out;
    }

    public static long liveJump(int id, boolean taken) {
        long sum = 0;
        for (Part p : unfolded()) {
            sum += p.jumpCount(id, taken);
        }
        return sum;
    }

    public static long liveDropped() {
        long sum = 0;
        for (Part p : unfolded()) {
            sum += p.dropped();
        }
        return sum;
    }

    // ---- reading one request -----------------------------------------------------------------------------------------------------

    /** What a request recorded, in the shapes of the global counters. An unknown id (never begun, released, expired) is an empty view. */
    public static final class View {
        private final Request request;

        private View(Request request) {
            this.request = request;
        }

        /** The capture the request recorded in, null for an unknown request. */
        Recorder.State capture() {
            return request == null ? null : request.state;
        }

        /** The CRC-32 of the file as the request recorded it, null when it recorded nothing of it. */
        String source(String canonicalPath) {
            Recorder.State.Source source = request == null ? null : request.sources.get(canonicalPath);
            return source == null ? null : source.crc32();
        }

        public boolean known() {
            return request != null;
        }

        public boolean live() {
            return request != null && request.isLive();
        }

        /** Changes while the request or a task of it runs, never after: lets a caller keep an analysis of a finished request. */
        public String stamp() {
            if (request == null) {
                return "none";
            }
            return request.isLive() || !request.live.isEmpty() || !request.detached.isEmpty()
                ? "live-" + System.nanoTime() : "ended-" + request.endedAt + "-" + request.merges;
        }

        /** Threads of the request that are still running after it ended: what it reports may still grow. */
        public int threadsRunning() {
            return request == null ? 0 : request.detached.size();
        }

        private List<Part> parts() {
            List<Part> all = new ArrayList<>();
            all.add(request.report);
            all.addAll(request.live);
            if (withThreads) {
                all.addAll(request.detached);
            }
            return all;
        }

        public Map<Integer, Long> byPath(String canonicalPath) {
            return sum(true, canonicalPath);
        }

        public Map<Integer, Long> byPage(Class<?> pageClass) {
            return sum(false, pageClass);
        }

        private Map<Integer, Long> sum(boolean path, Object key) {
            Map<Integer, Long> out = new TreeMap<>();
            if (request == null) {
                return out;
            }
            synchronized (request) {
                for (Part p : parts()) {
                    Map<Integer, Cell> m = path ? p.byPath.get(key) : p.byPage.get(key);
                    if (m != null) {
                        m.forEach((o, c) -> out.merge(o, c.get(), Long::sum));
                    }
                }
            }
            return out;
        }

        /** Whether the request ran a statement of the file (given by its page classes and its canonical path). */
        public boolean touched(List<Class<?>> pageClasses, String canonicalPath) {
            if (request == null) {
                return false;
            }
            synchronized (request) {
                for (Part p : parts()) {
                    Map<Integer, Cell> m = p.byPath.get(canonicalPath);
                    if (m != null && !m.isEmpty()) {
                        return true;
                    }
                    for (Class<?> c : pageClasses) {
                        m = p.byPage.get(c);
                        if (m != null && !m.isEmpty()) {
                            return true;
                        }
                    }
                }
            }
            return false;
        }

        public long jump(int id, boolean taken) {
            if (request == null) {
                return 0;
            }
            long sum = 0;
            synchronized (request) {
                for (Part p : parts()) {
                    sum += p.jumpCount(id, taken);
                }
            }
            return sum;
        }

        /** Hits this request could not record (its budget was spent). */
        public long dropped() {
            if (request == null) {
                return 0;
            }
            long sum = 0;
            synchronized (request) {
                for (Part p : parts()) {
                    sum += p.dropped();
                }
            }
            return sum;
        }

        public long entries() {
            return request == null ? 0 : request.report.held();
        }
    }

    private static final View UNKNOWN = new View(null);

    public static View view(String id) {
        evict();
        Request r = id == null || id.isEmpty() ? null : REQUESTS.get(id);
        return r == null ? UNKNOWN : new View(r);
    }

    /** For the tests: the length of the list of finished reports. */
    static int finishedKept() {
        return ENDED.size();
    }

    /** For the tests: how many reports are kept (live and finished). */
    static int kept() {
        return REQUESTS.size();
    }

    static void clearForTests() {
        REQUESTS.clear();
        ENDED.clear();
        RUNNING_PARTS.clear();
        OPEN_EXPLICIT.set(0);
        OPEN_SCRATCH.set(0);
        Recorder.scratch = false;
        RUNNING.set(0);
        DETACHED.set(0);
        withThreads = true;
        auto = false;
        liveRead = false;
        refresh();
    }
}
