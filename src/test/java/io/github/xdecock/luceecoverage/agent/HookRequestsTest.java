package io.github.xdecock.luceecoverage.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.xdecock.luceecoverage.Coverage;
import io.github.xdecock.luceecoverage.Recorder;
import io.github.xdecock.luceecoverage.Requests;
import lucee.runtime.Page;
import lucee.runtime.PageContext;
import lucee.runtime.PageSource;
import lucee.runtime.engine.ExecutionLog;

/** Per-request coverage through the log the agent gives Lucee: one log per page context, as Lucee builds and releases them. */
class HookRequestsTest {

    @TempDir
    File dir;

    private final ClassLoader loader = HookRequestsTest.class.getClassLoader();

    @BeforeEach
    @AfterEach
    void clean() {
        Coverage.perRequestAuto(false);
        Coverage.liveGlobalRead(false);
        Recorder.active = false;
        Coverage.start();
        Coverage.stop();
        Coverage.start();
    }

    /** A page context and its log, as Lucee's initialize() makes them. */
    private final class Ctx {
        final PageContext pc;
        final ExecutionLog log;

        Ctx(String file, Ctx parent) {
            PageSource source = new PageSource(path(file), new Page() {
            });
            pc = new PageContext(source, parent == null ? null : parent.pc);
            log = (ExecutionLog) Hook.log(pc, loader);
            pc.setExecutionLog(log);
        }

        void hit(int position, String id) {
            log.start(position, id);
        }

        void release() {
            log.release();
        }
    }

    private String path(String name) {
        return Recorder.canonical(new File(dir, name).getPath());
    }

    private long global(String file, int position) {
        return Recorder.state().counter(path(file), position).sum();
    }

    private static long of(Map<Integer, Long> m, int position) {
        return m.getOrDefault(position, 0L);
    }

    @Test
    void withTheFeatureOffTheLogRecordsGloballyAsBefore() {
        Coverage.start();
        Ctx a = new Ctx("a.cfm", null);
        a.hit(5, "x");
        a.hit(5, "x");
        assertEquals(2, global("a.cfm", 5));
        assertEquals("", Coverage.currentRequest());
        assertTrue(Coverage.requests().isEmpty());
        a.release();
    }

    @Test
    void anExplicitRequestIsReportedByIdAndFoldedIntoTheGlobalCountersWhenItEnds() {
        Coverage.start();
        Ctx a = new Ctx("a.cfm", null);
        a.hit(1, "x"); // before the request: global
        Coverage.beginRequest("one", a.pc);
        a.hit(5, "y");
        a.hit(5, "y");
        a.hit(7, "z");
        assertEquals("one", Coverage.currentRequest());
        assertTrue(Coverage.requestRunning("one"));
        // readable from inside the request, and not in the global counters yet
        assertEquals(2, of(Requests.view("one").byPath(path("a.cfm")), 5));
        assertEquals(0, global("a.cfm", 5));
        assertEquals(1, Coverage.requestsRunning());

        assertTrue(Coverage.endRequest("one"));
        assertEquals(0, Coverage.requestsRunning());
        assertFalse(Coverage.requestRunning("one"));
        assertEquals(2, global("a.cfm", 5));
        assertEquals(1, global("a.cfm", 7));
        assertEquals(1, global("a.cfm", 1));
        assertEquals(2, of(Requests.view("one").byPath(path("a.cfm")), 5));
        // what the log records after the end is global again
        a.hit(9, "w");
        assertEquals(1, global("a.cfm", 9));
        a.release();
        Coverage.releaseRequest("one");
        assertEquals(0, of(Requests.view("one").byPath(path("a.cfm")), 5));
        Coverage.releaseRequest("one"); // unknown: a no-op
        assertFalse(Coverage.endRequest("one"));
    }

    @Test
    void twoExplicitRequestsOnTwoLogsDoNotMix() {
        Coverage.start();
        Ctx a = new Ctx("a.cfm", null);
        Ctx b = new Ctx("a.cfm", null);
        Coverage.beginRequest("A", a.pc);
        Coverage.beginRequest("B", b.pc);
        a.hit(1, "x");
        a.hit(1, "x");
        b.hit(1, "x");
        b.hit(2, "y");
        Coverage.endRequest("A");
        Coverage.endRequest("B");
        assertEquals(2, of(Requests.view("A").byPath(path("a.cfm")), 1));
        assertEquals(0, of(Requests.view("A").byPath(path("a.cfm")), 2));
        assertEquals(1, of(Requests.view("B").byPath(path("a.cfm")), 1));
        assertEquals(1, of(Requests.view("B").byPath(path("a.cfm")), 2));
        assertEquals(3, global("a.cfm", 1)); // the global report is the sum
        assertEquals(1, global("a.cfm", 2));
    }

    @Test
    void aRequestThatTouchesNoFileDoesNotListIt() {
        Coverage.start();
        Ctx a = new Ctx("a.cfm", null);
        Coverage.beginRequest("r", a.pc);
        a.hit(1, "x");
        Coverage.endRequest("r");
        List<Class<?>> none = new ArrayList<>();
        assertTrue(Coverage.requestTouched(none, path("a.cfm"), "r"));
        assertFalse(Coverage.requestTouched(none, path("b.cfm"), "r"));
        assertFalse(Coverage.requestTouched(none, path("a.cfm"), "unknown"));
    }

    @Test
    void anEndedIdThatIsReusedStartsAgainAndALiveOneIsRefused() {
        Coverage.start();
        Ctx a = new Ctx("a.cfm", null);
        Coverage.beginRequest("r", a.pc);
        assertThrows(IllegalStateException.class, () -> Coverage.beginRequest("r", a.pc));
        a.hit(1, "x");
        Coverage.endRequest("r");
        Coverage.beginRequest("r", a.pc);
        assertEquals(0, of(Requests.view("r").byPath(path("a.cfm")), 1));
        Coverage.endRequest("r");
        assertThrows(IllegalArgumentException.class, () -> Coverage.beginRequest("", a.pc));
        assertThrows(IllegalStateException.class, () -> Coverage.beginRequest("q", new PageContext(null)));
    }

    @Test
    void theAutomaticModeMakesARequestOfEachLogAndReleaseEndsIt() {
        Coverage.start();
        Coverage.perRequestAuto(true);
        Ctx a = new Ctx("a.cfm", null);
        Ctx b = new Ctx("a.cfm", null);
        a.hit(1, "x");
        b.hit(1, "x");
        b.hit(1, "x");
        String ida = Requests.currentId(); // this thread bound the last one that wrote
        assertFalse(ida.isEmpty());
        assertEquals(2, Coverage.requests().size());
        assertEquals(2, Coverage.requestsRunning());
        assertEquals(0, global("a.cfm", 1));
        a.release();
        b.release(); // what Lucee does after an abort or a timeout too
        assertEquals(0, Coverage.requestsRunning());
        assertEquals(3, global("a.cfm", 1));
        // each is reported alone
        List<Long> counts = new ArrayList<>();
        for (String id : Coverage.requests()) {
            counts.add(of(Requests.view(id).byPath(path("a.cfm")), 1));
        }
        counts.sort(null);
        assertEquals(List.of(1L, 2L), counts);
    }

    @Test
    void aTaskStartedByARequestIsCreditedToIt() throws Exception {
        Coverage.start();
        Ctx root = new Ctx("a.cfm", null);
        Coverage.beginRequest("r", root.pc);
        root.hit(1, "x");
        Ctx child = new Ctx("a.cfm", root); // cfthread: its own page context and log, on its own thread
        Thread t = new Thread(() -> {
            child.hit(1, "x");
            child.hit(2, "y");
            child.release();
        });
        t.start();
        t.join();
        Coverage.endRequest("r");
        Map<Integer, Long> hits = Requests.view("r").byPath(path("a.cfm"));
        assertEquals(2, of(hits, 1));
        assertEquals(1, of(hits, 2));
        assertEquals(2, global("a.cfm", 1));
        // a task of an automatic request too, with its parent's request even when the parent had no event yet
        Coverage.perRequestAuto(true);
        Ctx p = new Ctx("a.cfm", null);
        Ctx c = new Ctx("a.cfm", p);
        c.hit(3, "z");
        p.hit(3, "z");
        c.release();
        p.release();
        int found = 0;
        for (String id : Coverage.requests()) {
            if (id.startsWith("auto-")) {
                found++;
                assertEquals(2, of(Requests.view(id).byPath(path("a.cfm")), 3));
            }
        }
        assertEquals(1, found);
    }

    @Test
    void aTaskThatEndsBeforeItsParentIsNotLostNorCountedTwice() throws Exception {
        Coverage.start();
        Coverage.perRequestAuto(true);
        Ctx root = new Ctx("a.cfm", null);
        root.hit(1, "x");
        Ctx child = new Ctx("a.cfm", root);
        child.hit(1, "x");
        child.release();
        root.hit(1, "x");
        root.release();
        assertEquals(3, global("a.cfm", 1));
        String id = Coverage.requests().get(0);
        assertEquals(3, of(Requests.view(id).byPath(path("a.cfm")), 1));
    }

    @Test
    void stopFoldsTheRequestsThatAreStillRunningAndTheirEndAddsNothing() {
        Coverage.start();
        Ctx a = new Ctx("a.cfm", null);
        Coverage.beginRequest("r", a.pc);
        a.hit(1, "x");
        a.hit(1, "x");
        Coverage.stop();
        assertEquals(2, global("a.cfm", 1));
        assertEquals(1, Coverage.requestsRunning()); // still running: the caller knows its report is not final
        Coverage.endRequest("r");
        assertEquals(2, global("a.cfm", 1)); // not twice
        assertEquals(2, of(Requests.view("r").byPath(path("a.cfm")), 1));
        assertEquals(0, Coverage.requestsRunning());
    }

    @Test
    void aNewCaptureForgetsTheReportsAndALateEndCannotReachIt() {
        Coverage.start();
        Ctx a = new Ctx("a.cfm", null);
        Coverage.beginRequest("r", a.pc);
        a.hit(1, "x");
        Coverage.start();
        assertTrue(Coverage.requests().isEmpty());
        a.release(); // folds into the capture it began in, not the new one
        assertEquals(0, global("a.cfm", 1));
        assertFalse(Coverage.endRequest("r"));
    }

    @Test
    void theBudgetOfARequestKeepsTheSemanticsOfTheRecorder() {
        String key = "lucee.coverage.maxRequestEntries";
        System.setProperty(key, "2");
        try {
            Coverage.start();
            Ctx a = new Ctx("a.cfm", null);
            Coverage.beginRequest("r", a.pc);
            for (int i = 0; i < 5; i++) {
                a.hit(i, "id" + i);
                a.hit(i, "id" + i);
            }
            Coverage.endRequest("r");
            assertEquals(6, Coverage.droppedHits("r")); // three statements, twice
            assertEquals(6, Coverage.droppedHits());
            assertEquals(2, global("a.cfm", 0));
            assertEquals(2, global("a.cfm", 1));
        } finally {
            System.clearProperty(key);
        }
    }

    @Test
    void finishedReportsAreKeptUpToACapAndTheOldestGoesFirst() {
        System.setProperty("lucee.coverage.maxRequests", "3");
        try {
            Coverage.start();
            Ctx a = new Ctx("a.cfm", null);
            for (int i = 0; i < 6; i++) {
                Coverage.beginRequest("r" + i, a.pc);
                a.hit(1, "x");
                Coverage.endRequest("r" + i);
            }
            assertEquals(List.of("r3", "r4", "r5"), Coverage.requests());
            assertEquals(6, global("a.cfm", 1)); // the global report keeps what the released ones counted
        } finally {
            System.clearProperty("lucee.coverage.maxRequests");
        }
    }

    @Test
    void anExpiredReportIsAnEmptyOne() {
        System.setProperty("lucee.coverage.requestTtl", "0");
        try {
            Coverage.start();
            Ctx a = new Ctx("a.cfm", null);
            Coverage.beginRequest("old", a.pc);
            a.hit(1, "x");
            Coverage.endRequest("old");
            Coverage.beginRequest("new", a.pc);
            Coverage.endRequest("new"); // retiring "new" expires "old"
            assertFalse(Coverage.requests().contains("old"));
            assertEquals(0, of(Requests.view("old").byPath(path("a.cfm")), 1));
            assertFalse(Coverage.endRequest("old"));
        } finally {
            System.clearProperty("lucee.coverage.requestTtl");
        }
    }

    /** The exactness test: many threads, each its own request, the same statements, counts exact per request and in the global report. */
    @Test
    void theCountsOfConcurrentRequestsAreExactAndTheGlobalReportIsTheirSum() throws Exception {
        Coverage.start();
        Coverage.perRequestAuto(true);
        int threads = 16;
        int rounds = 200_000;
        CountDownLatch go = new CountDownLatch(1);
        List<Thread> all = new ArrayList<>();
        List<String> ids = java.util.Collections.synchronizedList(new ArrayList<>());
        AtomicLong failures = new AtomicLong();
        for (int t = 0; t < threads; t++) {
            int n = rounds + t * 1000; // each request a count of its own
            Thread th = new Thread(() -> {
                try {
                    Ctx c = new Ctx("a.cfm", null);
                    go.await();
                    for (int i = 0; i < n; i++) {
                        c.hit(1 + (i & 3), "s" + (i & 3));
                    }
                    ids.add(Coverage.currentRequest());
                    c.release();
                } catch (Throwable e) {
                    failures.incrementAndGet();
                }
            });
            all.add(th);
            th.start();
        }
        go.countDown();
        for (Thread th : all) {
            th.join();
        }
        assertEquals(0, failures.get());
        long total = 0;
        for (int t = 0; t < threads; t++) {
            total += rounds + t * 1000;
        }
        long sum = 0;
        for (String id : ids) {
            Map<Integer, Long> m = Requests.view(id).byPath(path("a.cfm"));
            long mine = m.values().stream().mapToLong(Long::longValue).sum();
            sum += mine;
        }
        assertEquals(total, sum);
        long globalSum = 0;
        for (int p = 1; p <= 4; p++) {
            globalSum += global("a.cfm", p);
        }
        assertEquals(total, globalSum);
        List<Long> per = new ArrayList<>();
        for (String id : ids) {
            per.add(Requests.view(id).byPath(path("a.cfm")).values().stream().mapToLong(Long::longValue).sum());
        }
        per.sort(null);
        for (int t = 0; t < threads; t++) {
            assertEquals(rounds + t * 1000L, per.get(t));
        }
    }

    /**
     * A global read that adds the running requests: never above the final count, never below the previous read, nothing counted twice while requests
     * finish and fold, exact once they are all finished.
     */
    @Test
    void aLiveGlobalReadIsBetweenThePreviousReadAndTheFinalCount() throws Exception {
        Coverage.start();
        Coverage.perRequestAuto(true);
        Coverage.liveGlobalRead(true);
        int threads = 8;
        int per = 300_000;
        AtomicBoolean stop = new AtomicBoolean();
        List<Thread> all = new ArrayList<>();
        CountDownLatch go = new CountDownLatch(1);
        for (int t = 0; t < threads; t++) {
            Thread th = new Thread(() -> {
                try {
                    // several short requests a thread: they finish and fold while the reader reads
                    go.await();
                    for (int r = 0; r < 30; r++) {
                        Ctx c = new Ctx("a.cfm", null);
                        for (int i = 0; i < per / 30; i++) {
                            c.hit(1, "x");
                        }
                        c.release();
                    }
                } catch (Throwable e) {
                    throw new RuntimeException(e);
                }
            });
            all.add(th);
            th.start();
        }
        List<Long> reads = new ArrayList<>();
        Thread reader = new Thread(() -> {
            while (!stop.get()) {
                reads.add(liveTotal());
                Thread.yield();
            }
        });
        reader.start();
        go.countDown();
        for (Thread th : all) {
            th.join();
        }
        stop.set(true);
        reader.join();
        long fin = liveTotal();
        long exact = (long) threads * per;
        assertEquals(exact, fin);
        assertEquals(exact, global("a.cfm", 1)); // all folded: the plain global read is exact too
        long prev = 0;
        for (long r : reads) {
            assertTrue(r >= prev, "a read went down: " + prev + " then " + r);
            assertTrue(r <= exact, "a read above the final count: " + r);
            prev = r;
        }
        assertTrue(reads.size() > 3, "the reader should have read while the threads ran");
    }

    private long liveTotal() {
        try {
            Class<?> pageClass = Page.class;
            return Coverage.pageHitsOf(List.of(pageClass), path("a.cfm"), 0, null).getOffsets().values().stream().mapToLong(Long::longValue).sum();
        } catch (Exception e) {
            // the stand-in page has no file to read: use the lock and the counters directly
            Requests.lockRead();
            try {
                Map<Integer, Long> live = Requests.liveByPath(path("a.cfm"));
                long g = Recorder.state().counter(path("a.cfm"), 1).sum();
                return g + live.getOrDefault(1, 0L);
            } finally {
                Requests.unlockRead();
            }
        }
    }

    @Test
    void aRequestEndedByTheCapOnOpenRequestsLeavesItsLogRecordingGlobally() {
        System.setProperty("lucee.coverage.maxLiveRequests", "1");
        try {
            Coverage.start();
            Ctx a = new Ctx("a.cfm", null);
            Coverage.beginRequest("one", a.pc);
            a.hit(5, "x");
            Ctx b = new Ctx("b.cfm", null);
            Coverage.beginRequest("two", b.pc); // over the cap: "one" is ended
            a.hit(5, "x");
            a.hit(5, "x");
            assertEquals(3, global("a.cfm", 5));
            assertEquals("two", Coverage.currentRequest());
            a.release(); // leave nothing running for the next test
            b.release();
        } finally {
            System.clearProperty("lucee.coverage.maxLiveRequests");
        }
    }

    @Test
    void aRequestEndedByTheCapUnderALaterOneOfItsLogIsNotGivenBackToIt() {
        System.setProperty("lucee.coverage.maxLiveRequests", "2");
        try {
            Coverage.start();
            Ctx a = new Ctx("a.cfm", null);
            Coverage.beginRequest("outer", a.pc);
            a.hit(5, "x");
            Coverage.beginRequest("inner", a.pc);
            Ctx b = new Ctx("b.cfm", null);
            Coverage.beginRequest("other", b.pc); // over the cap: "outer", under "inner", is ended
            Coverage.endRequest("inner");
            a.hit(5, "x");
            assertEquals(2, global("a.cfm", 5));
            a.release();
            b.release();
        } finally {
            System.clearProperty("lucee.coverage.maxLiveRequests");
        }
    }
}
