package io.github.xdecock.luceecoverage.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.xdecock.luceecoverage.Coverage;
import io.github.xdecock.luceecoverage.Recorder;

/** The jumps of code that is in no request: one set of counters per thread, summed when read. */
class ThreadCountsTest {

    private final ClassLoader loader = new URLClassLoader(new URL[0], null);

    @BeforeEach
    void start() {
        Coverage.perRequestAuto(false);
        Coverage.start();
    }

    @AfterEach
    void stop() {
        Recorder.active = false;
        Probes.discard(loader, "threads$cf");
    }

    private int jumps(int n) {
        Probes.begin(loader, "threads$cf");
        int first = Probes.add(loader, "threads$cf", "m", 1, 153);
        for (int i = 1; i < n; i++) {
            Probes.add(loader, "threads$cf", "m", i, 153);
        }
        return first;
    }

    private static void run(Thread... threads) throws InterruptedException {
        for (Thread t : threads) {
            t.start();
        }
        for (Thread t : threads) {
            t.join();
        }
    }

    @Test
    void noHitIsLostWhenThreadsGoThroughTheSameJump() throws Exception {
        int id = jumps(1);
        Thread[] threads = new Thread[8];
        CountDownLatch go = new CountDownLatch(1);
        for (int t = 0; t < threads.length; t++) {
            threads[t] = new Thread(() -> {
                try {
                    go.await();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
                for (int i = 0; i < 200_000; i++) {
                    Probes.i1(0, id, 153); // IFEQ with 0: taken
                }
            });
            threads[t].start();
        }
        go.countDown();
        for (Thread t : threads) {
            t.join();
        }
        assertEquals(8 * 200_000, Probes.hits(id, true));
        assertEquals(0, Probes.hits(id, false));
    }

    @Test
    void theCountsOfEndedThreadsAreKeptAndTheirSetsAreNot() throws Exception {
        int id = jumps(1);
        for (int round = 0; round < 1000; round++) {
            run(new Thread(() -> Probes.i1(0, id, 153)));
        }
        assertTrue(Probes.threadSets() <= 65, "ended threads are dropped as new ones come: " + Probes.threadSets());
        assertEquals(1000, Probes.hits(id, true));
        assertTrue(Probes.threadSets() <= 1, "a read drops the rest: only the thread of the tests may have one");
        assertEquals(1000, Probes.hits(id, true), "once");
    }

    @Test
    void aNewCaptureForgetsTheCountsOfRunningAndEndedThreads() throws Exception {
        int id = jumps(1);
        Probes.i1(0, id, 153);
        run(new Thread(() -> Probes.i1(0, id, 153)));
        assertEquals(2, Probes.hits(id, true));
        run(new Thread(() -> Probes.i1(0, id, 153)));
        Coverage.start();
        assertEquals(0, Probes.hits(id, true));
        Probes.i1(0, id, 153); // this thread's set goes on in the new capture
        assertEquals(1, Probes.hits(id, true));
    }

    @Test
    void releasingAClassFreesTheCountersItsThreadsHold() throws Exception {
        int first = jumps(3 * 2048); // more than two whole chunks
        int whole = first + 2048;
        CountDownLatch counted = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(1);
        Thread alive = new Thread(() -> {
            Probes.i1(0, whole, 153);
            counted.countDown();
            try {
                done.await();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        });
        alive.start();
        counted.await();
        Probes.i1(0, whole, 153);
        assertTrue(Probes.threadSetsHolding(whole) >= 2);
        Probes.discard(loader, "threads$cf");
        assertEquals(0, Probes.threadSetsHolding(whole));
        done.countDown();
        alive.join();
    }

    @Test
    void aProbeOfAReleasedClassThatStillRunsKeepsNoCounters() throws Exception {
        int first = jumps(3 * 2048);
        int whole = first + 2048;
        Probes.i1(0, whole, 153);
        Probes.discard(loader, "threads$cf"); // the page was compiled again: its old class may still be running
        Probes.i1(0, whole, 153);
        run(new Thread(() -> Probes.i1(0, whole, 153)), new Thread(() -> Probes.i1(0, whole, 153)));
        assertEquals(0, Probes.threadSetsHolding(whole), "nothing would free them again");
    }

    /** Two busy threads of one slot must not write the shared array on every hit. */
    @Test
    void theFirstThreadOfASlotKeepsIt() throws Exception {
        int id = jumps(1);
        Probes.i1(0, id, 153);
        long slot = Thread.currentThread().getId() % 256;
        Thread other;
        do {
            other = new Thread(() -> Probes.i1(0, id, 153));
        } while (other.getId() % 256 != slot);
        run(other);
        assertTrue(Probes.threadCached(Thread.currentThread()));
        assertEquals(2, Probes.hits(id, true));
    }

    @Test
    void stopLeavesNoCounterInAnyThreadAndKeepsTheCounts() throws Exception {
        int id = jumps(1);
        Probes.i1(0, id, 153);
        run(new Thread(() -> Probes.i1(0, id, 153)));
        Coverage.stop();
        assertEquals(0, Probes.threadSetsHolding(id));
        assertEquals(2, Probes.hits(id, true));
    }

    @Test
    void readsWhileThreadsComeAndGoNeverGoBackAndEndExact() throws Exception {
        int id = jumps(1);
        List<Thread> threads = new ArrayList<>();
        Thread maker = new Thread(() -> {
            for (int i = 0; i < 2000; i++) {
                Thread t = new Thread(() -> Probes.i1(0, id, 153));
                threads.add(t);
                t.start();
            }
        });
        maker.start();
        long last = 0;
        while (maker.isAlive()) {
            long now = Probes.hits(id, true);
            assertTrue(now >= last, now + " after " + last);
            last = now;
        }
        maker.join();
        for (Thread t : threads) {
            t.join();
        }
        assertEquals(2000, Probes.hits(id, true));
    }
}
