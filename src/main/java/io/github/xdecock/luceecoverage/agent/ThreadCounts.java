package io.github.xdecock.luceecoverage.agent;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Iterator;
import java.util.List;
import java.util.function.Consumer;

/**
 * The jump counts that are of no request, exact under concurrency: one set of counters per thread. A thread writes only its own set, with plain
 * stores (no atomic, no cell two cores write), so nothing is lost. {@link Probes} sums the sets when it reads, and takes the counts of a thread
 * that ended into its own table, under its lock: the sets are registered and dropped under that lock too.
 *
 * <p>A set holds no page and no class loader, and its thread only weakly. It costs the chunks of {@link #CHUNK} jumps the thread went through,
 * 1 KB each, for as long as the thread lives; the sets of ended threads go when there are twice as many as were left the last time.
 */
final class ThreadCounts {

    static final int BITS = 6;
    static final int CHUNK = 1 << BITS;
    private static final VarHandle CELL = MethodHandles.arrayElementVarHandle(long[].class);
    /** Ended threads are looked for only from this many sets on. */
    private static final int MIN_REAP = 64;
    private static final int CACHE_SLOTS = 256;

    /** The counters of one thread: two a jump (fall through, taken). */
    static final class Counts {
        @SuppressWarnings("deprecation")
        private final long tid = Thread.currentThread().getId();
        private final WeakReference<Thread> thread = new WeakReference<>(Thread.currentThread());
        /** Grown, and chunks dropped, under the set's lock; replaced by {@link ThreadCounts#clear} (a hit in flight goes to the capture that ends). */
        private volatile long[][] chunks = new long[4][];

        /** Only by the thread of the set. */
        private void add(int id, boolean taken, ThreadCounts owner) {
            long[][] all = chunks;
            int chunk = id >>> BITS;
            long[] cells = chunk < all.length ? all[chunk] : null;
            if (cells == null) {
                if (owner.released.get(chunk)) {
                    return; // an old class still running: no lock for each of its jumps
                }
                cells = grow(chunk, owner);
            }
            if (cells == null) {
                return; // the chunk was released: an old class is still running, and nothing reads its jumps
            }
            int cell = cell(id, taken);
            CELL.setOpaque(cells, cell, (long) CELL.getOpaque(cells, cell) + 1L);
        }

        private synchronized long[] grow(int chunk, ThreadCounts owner) {
            if (owner.released.get(chunk)) { // under the lock drop() takes: it sees the block made here, or this sees the release
                return null; // counters made now would never be freed
            }
            long[][] all = chunks;
            if (chunk >= all.length) {
                all = Arrays.copyOf(all, Math.max(chunk + 1, all.length * 2));
            }
            long[] cells = all[chunk];
            if (cells == null) {
                all[chunk] = cells = new long[CHUNK * 2];
            }
            chunks = all;
            return cells;
        }

        long get(int id, boolean taken) {
            long[][] all = chunks;
            int chunk = id >>> BITS;
            long[] cells = chunk < all.length ? all[chunk] : null;
            return cells == null ? 0L : (long) CELL.getOpaque(cells, cell(id, taken));
        }

        /** For the tests: whether the set has counters for the chunk of the id. */
        boolean holds(int id) {
            long[][] all = chunks;
            return id >>> BITS < all.length && all[id >>> BITS] != null;
        }

        private synchronized void drop(int from, int to) {
            long[][] all = chunks;
            for (int chunk = from >>> BITS; chunk < all.length && chunk < to >>> BITS; chunk++) {
                all[chunk] = null;
            }
        }

        private static int cell(int id, boolean taken) {
            return ((id & (CHUNK - 1)) << 1) | (taken ? 1 : 0);
        }
    }

    /** What an ended thread counted for one way of one jump. */
    interface Sink {
        void accept(int id, boolean taken, long count);
    }

    private final ThreadLocal<Counts> mine = new ThreadLocal<>();
    /** Under {@link #lock}, as is everything that reads the sets. */
    private final List<Counts> sets = new ArrayList<>();
    private int reapAt = MIN_REAP;
    /** The chunks of ids that were released (their ids are not given again): replaced whole, never changed in place. */
    private volatile BitSet released = new BitSet();
    /**
     * By thread id, to skip the ThreadLocal lookup, which costs more than the count. A slot stays with its thread until that one is reaped: the
     * others of the slot pay the lookup, and share nothing.
     */
    private final Counts[] cache = new Counts[CACHE_SLOTS];
    private final Object lock;
    private final Sink ended;

    ThreadCounts(Object lock, Sink ended) {
        this.lock = lock;
        this.ended = ended;
    }

    /** Counts a jump for the calling thread. */
    @SuppressWarnings("deprecation") // Thread.getId(): threadId() is Java 19
    void hit(int id, boolean taken) {
        long tid = Thread.currentThread().getId();
        int slot = (int) tid & (CACHE_SLOTS - 1);
        Counts s = cache[slot];
        // Only its own thread matches a set, so it needs no synchronization. By identity, the id only picks the slot: the JVM may give an ended
        // thread's id to a new one, whose hits would then go to a set being reaped.
        if (s == null || s.thread.get() != Thread.currentThread()) {
            s = mine.get();
            if (s == null) {
                s = register();
            }
            if (cache[slot] == null) {
                cache[slot] = s; // never taken from another thread: two busy ones would write the array on every hit
            }
        }
        s.add(id, taken, this);
    }

    private Counts register() {
        Counts s = new Counts();
        synchronized (lock) {
            if (sets.size() >= reapAt) {
                reap();
            }
            sets.add(s);
        }
        mine.set(s);
        return s;
    }

    /**
     * Takes the counts of the threads that ended and drops their sets. Under the lock. Seeing that a thread is not alive makes all it wrote
     * visible (JLS 17.4.4). A thread already collected had ended too, and that the JVM publishes its writes is relied on: holding the thread
     * instead would keep its class loader.
     */
    void reap() {
        for (Iterator<Counts> it = sets.iterator(); it.hasNext();) {
            Counts s = it.next();
            Thread t = s.thread.get();
            if (t != null && t.isAlive()) {
                continue;
            }
            move(s.chunks);
            int slot = (int) s.tid & (CACHE_SLOTS - 1);
            if (cache[slot] == s) {
                cache[slot] = null;
            }
            it.remove();
        }
        reapAt = Math.max(MIN_REAP, sets.size() * 2);
    }

    private void move(long[][] all) {
        for (int chunk = 0; chunk < all.length; chunk++) {
            if (all[chunk] == null) {
                continue;
            }
            for (int i = 0; i < CHUNK * 2; i++) {
                long n = (long) CELL.getOpaque(all[chunk], i);
                if (n != 0) {
                    ended.accept((chunk << BITS) + (i >> 1), (i & 1) == 1, n);
                }
            }
        }
    }

    /** Moves every count to the ended ones and frees the counters of every thread: nothing records any more. Under the lock. */
    void settle() {
        reap();
        for (Counts s : sets) {
            synchronized (s) {
                move(s.chunks);
                s.chunks = new long[4][];
            }
        }
    }

    /** Every set, for a read. Under the lock. */
    void forEach(Consumer<Counts> each) {
        sets.forEach(each);
    }

    /** Frees the counters of the ids in [from, to), which are whole chunks. Under the lock. */
    void drop(int from, int to) {
        BitSet more = (BitSet) released.clone();
        more.set(from >>> BITS, to >>> BITS);
        released = more; // before the sets are gone through: see Counts.add
        sets.forEach(s -> s.drop(from, to));
    }

    /** Forgets the counts. Under the lock. */
    void clear() {
        reap();
        for (Counts s : sets) {
            synchronized (s) {
                s.chunks = new long[4][];
            }
        }
    }

    /** For the tests: whether the thread's set is the one its slot has. */
    @SuppressWarnings("deprecation")
    boolean cached(Thread thread) {
        Counts s = cache[(int) thread.getId() & (CACHE_SLOTS - 1)];
        return s != null && s.thread.get() == thread;
    }

    /** For the tests: how many threads have a set. Under the lock. */
    int size() {
        return sets.size();
    }
}
