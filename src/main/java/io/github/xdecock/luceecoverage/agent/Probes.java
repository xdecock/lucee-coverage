package io.github.xdecock.luceecoverage.agent;

import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

import io.github.xdecock.luceecoverage.Recorder;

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

        Owner(ClassLoader loader) {
            super(loader, QUEUE);
        }
    }

    /** class name -> the lines of its source that may hold an expression with a branch, kept from the compilation until the class is defined. */
    private static final Map<String, java.util.BitSet> CANDIDATES = new java.util.concurrent.ConcurrentHashMap<>();
    private static final int MAX_CANDIDATES = 20000;

    /** Says which lines of a page's source may hold an expression with a branch: the functions without one are not probed. */
    static void candidates(String className, java.util.BitSet lines) {
        if (CANDIDATES.size() >= MAX_CANDIDATES) {
            CANDIDATES.clear(); // classes that were never defined (loaded from a cache): the pages keep all their probes
        }
        CANDIDATES.put(className, lines);
    }

    /** The lines given to {@link #candidates}, once: null when the page was not looked at (it is probed whole). */
    static java.util.BitSet takeCandidates(String className) {
        return CANDIDATES.remove(className);
    }

    private static final ReferenceQueue<ClassLoader> QUEUE = new ReferenceQueue<>();
    private static final Map<ClassLoader, Owner> OWNERS = new WeakHashMap<>();
    /** id -> jump; the slot of a jump that was released is null (an id is never reused: a class that still runs may call it). */
    private static volatile Site[] sites = new Site[1024];
    private static int count;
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
        release(owner.byClass.put(className, new ArrayList<>()));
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
        return count++;
    }

    /** Forgets a class whose transformation failed or found nothing. */
    static synchronized void discard(ClassLoader loader, String className) {
        Owner owner = OWNERS.get(loader);
        if (owner != null) {
            release(owner.byClass.remove(className));
        }
    }

    private static void release(List<Site> jumps) {
        if (jumps != null) {
            for (Site site : jumps) {
                sites[site.id] = null;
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
    public static synchronized List<Map<String, Object>> jumps(Class<?> pageClass) {
        ClassLoader loader = pageClass.getClassLoader();
        Owner owner = loader == null ? null : OWNERS.get(loader);
        List<Site> found = owner == null ? null : owner.byClass.get(pageClass.getName());
        if (found == null) {
            return Collections.emptyList();
        }
        List<Map<String, Object>> out = new ArrayList<>(found.size());
        for (Site s : found) {
            Map<String, Object> m = new HashMap<>();
            m.put("line", s.line);
            m.put("method", s.method);
            m.put("opcode", s.opcode);
            m.put("fall", counter(s.id, false));
            m.put("taken", counter(s.id, true));
            out.add(m);
        }
        return out;
    }

    /** Forgets the counts (a new capture), not the jumps. */
    public static synchronized void reset() {
        purge();
        for (long[] chunk : chunks) {
            if (chunk != null) {
                for (int i = 0; i < chunk.length; i++) {
                    CELL.setOpaque(chunk, i, 0L);
                }
            }
        }
    }

    private static long counter(int id, boolean taken) {
        return (long) CELL.getOpaque(chunks[id >>> CHUNK_BITS], ((id & (CHUNK - 1)) << 1) | (taken ? 1 : 0));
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
        if (Recorder.active) {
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
}
