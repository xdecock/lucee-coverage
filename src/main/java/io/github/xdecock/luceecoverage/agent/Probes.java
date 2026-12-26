package io.github.xdecock.luceecoverage.agent;

import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

import io.github.xdecock.luceecoverage.Recorder;
import io.github.xdecock.luceecoverage.Requests;

/**
 * Counts which way every conditional jump of a compiled page goes, for the branches inside an expression (a ternary, the
 * operands of {@code &&} and {@code ||}, the left side of {@code ?:}), which Lucee's execution log cannot see: it logs
 * statements. {@link Transformer} writes a call to one of the {@code i1}/{@code i2}/{@code r1}/{@code r2} methods before
 * each jump with a copy of the jump's operands, so the jump itself, and with it the page's behaviour, is untouched.
 * Loaded by the bootstrap class loader and made visible to Lucee's page loaders by {@link Agent}.
 */
public final class Probes {

    /** One conditional jump of a page: where it is, and how often it fell through or was taken. */
    public static final class Site {
        public final String method;
        public final int line;
        public final int opcode;
        final int id;

        Site(int id, String method, int line, int opcode) {
            this.id = id;
            this.method = method;
            this.line = line;
            this.opcode = opcode;
        }
    }

    /**
     * The jumps of the classes one class loader defined. It refers to the loader weakly (and is queued when the loader is
     * collected), so that the jumps of pages whose loader is gone are released instead of piling up.
     */
    private static final class Owner extends WeakReference<ClassLoader> {
        final Map<String, List<Site>> byClass = new HashMap<>();
        /** The classes that should have probes and have none, see {@link #failed}. */
        final Set<String> notProbed = new HashSet<>();

        Owner(ClassLoader loader) {
            super(loader, QUEUE);
        }
    }

    /**
     * class name -> the lines of its source that may hold an expression with a branch, kept from the compilation until the class is defined. A name is
     * relative to its mapping, so pages of two class loaders can share one, and the compiler does not say which loader will define the class: what
     * is kept for a name is everything given for it until it is taken, so that no page is probed on the lines of another alone.
     */
    private static final Map<String, java.util.BitSet> CANDIDATES = new java.util.concurrent.ConcurrentHashMap<>();
    private static final int MAX_CANDIDATES = 20000;
    /** A page of the name could not be read: no line can be left out (compared by identity). */
    private static final java.util.BitSet WHOLE = new java.util.BitSet();

    /** Says which lines of a page's source may hold an expression with a branch (null: not known): the functions without one are not probed. */
    static void candidates(String className, java.util.BitSet lines) {
        if (CANDIDATES.size() >= MAX_CANDIDATES) {
            CANDIDATES.clear(); // classes that were never defined (loaded from a cache): the pages keep all their probes
        }
        CANDIDATES.merge(className, lines == null ? WHOLE : lines, Probes::union);
    }

    private static java.util.BitSet union(java.util.BitSet one, java.util.BitSet other) {
        if (one == WHOLE || other == WHOLE) {
            return WHOLE;
        }
        java.util.BitSet both = (java.util.BitSet) one.clone();
        both.or(other);
        return both;
    }

    /** The lines given to {@link #candidates}, once: null when the page was not looked at (it is probed whole). */
    static java.util.BitSet takeCandidates(String className) {
        java.util.BitSet lines = CANDIDATES.remove(className);
        return lines == WHOLE ? null : lines;
    }

    private static final ReferenceQueue<ClassLoader> QUEUE = new ReferenceQueue<>();
    private static final Map<ClassLoader, Owner> OWNERS = new WeakHashMap<>();
    /**
     * id -> jump; the slot of a jump that was released is null. An id is never reused: the class that was given it may still run (a page compiled again
     * while a request is in the old one), and requests and their reports keep counts by id, so a new jump with the id of an old one would be given its
     * counts. What a released jump costs beyond its slot here is given back a whole chunk of counters at a time, see {@link #release}.
     */
    private static volatile Site[] sites = new Site[1024];
    private static int count;
    /** For each chunk of {@link #chunks}, how many of its jumps are not released. */
    private static int[] liveInChunk = new int[8];
    private static volatile boolean enabled;

    /**
     * The counters: two a jump (fall through, taken) in chunks of {@link #CHUNK} jumps, so that growing never copies a chunk
     * that a page is writing to. A count is a plain read and write of a cell (opaque, so that it is seen eventually, without a
     * fence): two threads on one jump can lose a hit. What it never loses is whether a way was taken at all, which is what the
     * branch figures are made of, and the cost is a store where an atomic add (a LongAdder) was.
     */
    private static volatile long[][] chunks = new long[8][];
    private static final int CHUNK_BITS = 11;
    private static final int CHUNK = 1 << CHUNK_BITS;
    private static final VarHandle CELL = MethodHandles.arrayElementVarHandle(long[].class);
    /**
     * What the requests that ended counted, in chunks like {@link #chunks} and added to them when read. Only written under the lock of this class:
     * {@code count()} reads a cell and writes it back without one, which could put back the value from before a whole request was added to it.
     */
    private static volatile long[][] folded = new long[8][];

    private Probes() {
    }

    /** Set by the agent when it was started with the {@code expressions} argument. */
    static void enable() {
        enabled = true;
    }

    /** Whether the agent counts the jumps of the pages: CFML only asks for them (and for their analysis) when it does. */
    public static boolean enabled() {
        return enabled;
    }

    /** Starts the list of jumps of a page class: one that is transformed again (a recompiled page) replaces the old list. */
    static synchronized void begin(ClassLoader loader, String className) {
        purge();
        Owner owner = OWNERS.computeIfAbsent(loader, Owner::new);
        owner.notProbed.remove(className);
        release(owner.byClass.put(className, new ArrayList<>()));
    }

    /** A class whose probes could not be written (too large for the JVM with them, say): it runs as Lucee compiled it and counts no jump. */
    static synchronized void failed(ClassLoader loader, String className) {
        discard(loader, className);
        OWNERS.computeIfAbsent(loader, Owner::new).notProbed.add(className);
    }

    /** Whether the agent tried to probe the page class and could not: what its jumps would tell is not there, which is not "no jump". */
    public static synchronized boolean notProbed(Class<?> pageClass) {
        ClassLoader loader = pageClass.getClassLoader();
        Owner owner = loader == null ? null : OWNERS.get(loader);
        return owner != null && owner.notProbed.contains(pageClass.getName());
    }

    /** Registers a jump of the class being transformed; returns the id the probe passes back. */
    static synchronized int add(ClassLoader loader, String className, String method, int line, int opcode) {
        Site site = new Site(count, method, line, opcode);
        OWNERS.get(loader).byClass.get(className).add(site);
        if (count == sites.length) {
            sites = java.util.Arrays.copyOf(sites, count * 2);
        }
        sites[count] = site;
        int chunk = count >>> CHUNK_BITS;
        long[][] all = chunks;
        if (chunk >= all.length) {
            all = java.util.Arrays.copyOf(all, Math.max(chunk + 1, all.length * 2));
        }
        if (all[chunk] == null) {
            all[chunk] = new long[CHUNK * 2];
            chunks = all;
        }
        if (chunk >= liveInChunk.length) {
            liveInChunk = java.util.Arrays.copyOf(liveInChunk, all.length);
        }
        liveInChunk[chunk]++;
        return count++;
    }

    /** Forgets a class that is not probed: it failed, has nothing to probe or is left out. */
    static synchronized void discard(ClassLoader loader, String className) {
        Owner owner = OWNERS.get(loader);
        if (owner != null) {
            owner.notProbed.remove(className);
            release(owner.byClass.remove(className));
        }
    }

    private static void release(List<Site> jumps) {
        if (jumps != null) {
            for (Site site : jumps) {
                sites[site.id] = null;
                int chunk = site.id >>> CHUNK_BITS;
                // every id of the chunk was given and released: no new jump comes to it, and nothing lists the counts it holds
                if (--liveInChunk[chunk] == 0 && count >= (chunk + 1) << CHUNK_BITS) {
                    long[][] all = chunks;
                    all[chunk] = null;
                    chunks = all;
                    long[][] sums = folded;
                    if (chunk < sums.length) {
                        sums[chunk] = null;
                        folded = sums;
                    }
                }
            }
        }
    }

    /** Releases the jumps of the class loaders that were collected since. */
    private static void purge() {
        Reference<? extends ClassLoader> gone;
        while ((gone = QUEUE.poll()) != null) {
            for (List<Site> jumps : ((Owner) gone).byClass.values()) {
                release(jumps);
            }
            ((Owner) gone).byClass.clear();
        }
    }

    /** The jumps of a page class as maps (line, method, opcode, fall, taken), in code order; empty when it was not transformed. */
    public static List<Map<String, Object>> jumps(Class<?> pageClass) {
        return jumps(pageClass, null);
    }

    /**
     * The jumps with the counts of one request ({@code view} not null: the jumps themselves are the page's, the counts are the request's), or the
     * global ones; with {@link Requests#liveRead()} the global ones include the requests still running. Read under {@link Requests#lockRead()}.
     */
    public static List<Map<String, Object>> jumps(Class<?> pageClass, Requests.View view) {
        boolean live = view == null && Requests.addsRunning();
        if (live) {
            Requests.lockRead();
        }
        try {
            return jumpsOf(pageClass, view, live);
        } finally {
            if (live) {
                Requests.unlockRead();
            }
        }
    }

    /** Adds the jump cells of a part that ended (or that stop() folds) to the global ones, in {@link #folded}. */
    public static synchronized void fold(Requests.Part part) {
        part.forEachJump((id, taken, n) -> {
            long[][] live = chunks;
            int chunk = id >>> CHUNK_BITS;
            if (chunk >= live.length || live[chunk] == null) {
                return;
            }
            long[][] all = folded;
            if (chunk >= all.length) {
                all = java.util.Arrays.copyOf(all, live.length);
            }
            if (all[chunk] == null) {
                all[chunk] = new long[CHUNK * 2];
            }
            folded = all;
            int cell = ((id & (CHUNK - 1)) << 1) | (taken ? 1 : 0);
            CELL.setOpaque(all[chunk], cell, (long) CELL.getOpaque(all[chunk], cell) + n);
        });
    }

    /**
     * The sites of a page class, copied under the lock of this class: the counts are read after it is released. A request's view takes the request's
     * lock, and the end of a part holds that lock while it takes this one ({@link #fold}): reading a view under it would deadlock.
     */
    private static synchronized List<Site> sitesOf(Class<?> pageClass) {
        ClassLoader loader = pageClass.getClassLoader();
        Owner owner = loader == null ? null : OWNERS.get(loader);
        List<Site> found = owner == null ? null : owner.byClass.get(pageClass.getName());
        return found == null ? Collections.emptyList() : new ArrayList<>(found);
    }

    private static List<Map<String, Object>> jumpsOf(Class<?> pageClass, Requests.View view, boolean live) {
        List<Site> found = sitesOf(pageClass);
        List<Map<String, Object>> out = new ArrayList<>(found.size());
        for (Site s : found) {
            Map<String, Object> m = new HashMap<>();
            m.put("line", s.line);
            m.put("method", s.method);
            m.put("opcode", s.opcode);
            m.put("fall", view != null ? view.jump(s.id, false) : counter(s.id, false) + (live ? Requests.liveJump(s.id, false) : 0L));
            m.put("taken", view != null ? view.jump(s.id, true) : counter(s.id, true) + (live ? Requests.liveJump(s.id, true) : 0L));
            out.add(m);
        }
        return out;
    }

    /** Forgets the counts (a new capture), not the jumps. */
    public static synchronized void reset() {
        purge();
        zero(chunks);
        zero(folded);
    }

    private static void zero(long[][] all) {
        for (long[] chunk : all) {
            if (chunk != null) {
                for (int i = 0; i < chunk.length; i++) {
                    CELL.setOpaque(chunk, i, 0L);
                }
            }
        }
    }

    private static long counter(int id, boolean taken) {
        return read(chunks, id, taken) + read(folded, id, taken);
    }

    private static long read(long[][] all, int id, boolean taken) {
        int chunk = id >>> CHUNK_BITS;
        // a chunk can be released after its sites were copied (see jumpsOf): the class was replaced during the read
        long[] cells = chunk < all.length ? all[chunk] : null;
        return cells == null ? 0L : (long) CELL.getOpaque(cells, ((id & (CHUNK - 1)) << 1) | (taken ? 1 : 0));
    }

    /** For the tests: the cell count() reads and writes back. */
    static long liveCell(int id, boolean taken) {
        return read(chunks, id, taken);
    }

    /** For the tests: the write of a count() that read its cell earlier. */
    static void liveCell(int id, boolean taken, long value) {
        CELL.setOpaque(chunks[id >>> CHUNK_BITS], ((id & (CHUNK - 1)) << 1) | (taken ? 1 : 0), value);
    }

    /** For the tests: whether the counters of the chunk that holds the id are kept. */
    static boolean holdsCounters(int id) {
        return chunks[id >>> CHUNK_BITS] != null;
    }

    /** For the tests: how often the jump went the way (fall through, or taken). */
    static long hits(int id, boolean taken) {
        return counter(id, taken);
    }

    /** For the tests: the jump behind an id. */
    static Site siteOf(int id) {
        return sites[id];
    }

    private static void count(int id, boolean taken) {
        if (Recorder.active || Recorder.scratch) {
            // A request in progress (per-request coverage) counts the jump in its own cells, which only this thread writes: see Requests.
            // A scratch part (a probe of ours) is the thread's part whatever the capture does, and takes no jump while nothing records.
            if (Requests.on || Recorder.scratch) {
                Requests.Part part = Requests.current();
                if (part != null && (Recorder.active || part.isScratch()) && part.jump(id, taken)) {
                    return;
                }
            }
            if (!Recorder.active) {
                return;
            }
            // Never throws into the page: an id that is not here (a table that grew meanwhile) is not counted.
            long[][] all = chunks;
            int chunk = id >>> CHUNK_BITS;
            if (chunk < all.length) {
                long[] cells = all[chunk];
                if (cells != null) {
                    int cell = ((id & (CHUNK - 1)) << 1) | (taken ? 1 : 0);
                    CELL.setOpaque(cells, cell, (long) CELL.getOpaque(cells, cell) + 1L);
                }
            }
        }
    }

    // The parameters are the operands of the jump, then the id of its site and its opcode.

    public static void i1(int v, int id, int op) {
        boolean t;
        switch (op) {
            case 153: t = v == 0; break; // IFEQ
            case 154: t = v != 0; break; // IFNE
            case 155: t = v < 0; break;  // IFLT
            case 156: t = v >= 0; break; // IFGE
            case 157: t = v > 0; break;  // IFGT
            default: t = v <= 0; break;  // IFLE
        }
        count(id, t);
    }

    public static void i2(int a, int b, int id, int op) {
        boolean t;
        switch (op) {
            case 159: t = a == b; break; // IF_ICMPEQ
            case 160: t = a != b; break; // IF_ICMPNE
            case 161: t = a < b; break;  // IF_ICMPLT
            case 162: t = a >= b; break; // IF_ICMPGE
            case 163: t = a > b; break;  // IF_ICMPGT
            default: t = a <= b; break;  // IF_ICMPLE
        }
        count(id, t);
    }

    public static void r1(Object o, int id, int op) {
        count(id, op == 198 ? o == null : o != null); // IFNULL / IFNONNULL
    }

    public static void r2(Object a, Object b, int id, int op) {
        count(id, op == 165 ? a == b : a != b); // IF_ACMPEQ / IF_ACMPNE
    }

    // A ?: whose left side Lucee compiles in a method of its own (see Transformer.elvisMethods) reaches its right side by the null
    // test and by the catch of what the left side throws, which passes no test: the right arm is counted where both arrive, and the
    // test counts only the left one.

    /** Before the null test of such a ?:, with a copy of the value of the left side. */
    public static void elvisLeft(Object value, int id) {
        if (value != null) {
            count(id, false);
        }
    }

    /** Where the right side of such a ?: starts. */
    public static void elvisRight(int id) {
        count(id, true);
    }
}
