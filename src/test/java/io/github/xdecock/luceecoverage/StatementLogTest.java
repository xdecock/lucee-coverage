package io.github.xdecock.luceecoverage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import lucee.runtime.Page;
import lucee.runtime.PageContext;
import lucee.runtime.PageSource;
import lucee.runtime.engine.ExecutionLog;

/**
 * The cache in front of the statement lookups (see {@link StatementLog}): that it is used, and each reason for dropping it. A page source that counts
 * its {@code hashCode} calls tells a hit of the cache (no map was asked) from a lookup.
 */
class StatementLogTest {

    /** The compiled page the events come from: the log looks for the first {@code Page} on the stack. */
    static final class PageA extends Page {
        void statement(StatementLog log, Object source, int position, String id) {
            log.hit(source, position, id);
        }
    }

    static final class PageB extends Page {
        void statement(StatementLog log, Object source, int position, String id) {
            log.hit(source, position, id);
        }
    }

    /** A page source that counts how often a map asked for its hash: what the maps keyed by it cost on every event. */
    static final class Source extends PageSource {
        final AtomicInteger hashes = new AtomicInteger();

        Source(String path) {
            super(path, new PageA());
        }

        @Override
        public int hashCode() {
            hashes.incrementAndGet();
            return System.identityHashCode(this);
        }

        @Override
        public boolean equals(Object o) {
            return o == this;
        }
    }

    /** The log, with the engine-facing questions answered by the stand-ins. */
    static class Log extends StatementLog implements ExecutionLog {
        final PageContext pc;
        final Source source;

        Log(Source source) {
            this.source = source;
            this.pc = new PageContext(source);
            pc.setExecutionLog(this);
        }

        void hit(int position, String id) {
            new PageA().statement(this, source, position, id);
        }

        @Override
        protected Object pageContext() {
            return pc;
        }

        @Override
        protected Class<?> pageBase() {
            return Page.class;
        }

        @Override
        protected Class<?> loadedClass(Object s) {
            return PageA.class;
        }

        @Override
        protected boolean lookupsGivenUp(Object s) {
            return true;
        }

        @Override
        protected String pathOf(Object s) {
            return ((PageSource) s).getDisplayPath();
        }

        @Override
        protected Object runningSource() {
            return pc.getCurrentPageSource();
        }

        @Override
        protected String virtualPathOf(Object s) {
            return ((PageSource) s).getRealpathWithVirtual();
        }

        @Override
        public void init(PageContext pc, Map<String, String> arguments) {
        }

        @Override
        public void start(int position, String id) {
        }

        @Override
        public void end(int position, String id) {
        }

        @Override
        public void release() {
            released();
        }
    }

    @BeforeEach
    @AfterEach
    void clean() {
        Recorder.setMaxEntries(0);
        Coverage.perRequestAuto(false);
        Recorder.active = false;
        Coverage.start();
        Coverage.stop();
        Coverage.start();
        Recorder.active = true;
    }

    private static long hits(String path, int position) {
        return Recorder.state().counter(path, position).sum();
    }

    @Test
    void aRepeatedStatementIsServedWithoutAskingTheMaps() {
        Source s = new Source("/app/a.cfm");
        Log log = new Log(s);
        log.hit(5, "a");
        int afterFirst = s.hashes.get();
        assertTrue(afterFirst > 0, "the first hit works the statement out");

        for (int i = 0; i < 1000; i++) {
            log.hit(5, "a");
        }

        assertEquals(afterFirst, s.hashes.get(), "no map was asked for the next 1000");
        assertEquals(1001, hits("/app/a.cfm", 5));
    }

    @Test
    void anIdThatIsEqualButNotTheSameObjectIsLookedUpAndStillCounted() {
        Source s = new Source("/app/a.cfm");
        Log log = new Log(s);
        log.hit(5, new String("a"));
        int before = s.hashes.get();

        log.hit(5, new String("a"));

        assertTrue(s.hashes.get() > before, "identity says 'not the same' and the maps answer");
        assertEquals(2, hits("/app/a.cfm", 5));
    }

    @Test
    void theSameIdAtAnotherOffsetIsAnotherStatement() {
        Source s = new Source("/app/a.cfm");
        Log log = new Log(s);
        String id = "x";
        log.hit(5, id);
        log.hit(5, id);
        log.hit(6, id);
        log.hit(6, id);
        log.hit(5, id);

        assertEquals(3, hits("/app/a.cfm", 5));
        assertEquals(2, hits("/app/a.cfm", 6));
    }

    private static int slotOf(int position) {
        return (position * 0x9E3779B1) >>> 25; // StatementLog.SLOTS = 128
    }

    @Test
    void twoStatementsOnOneSlotTakeTurnsAndBothAreCountedExactly() {
        int first = 1;
        int second = 2;
        while (slotOf(second) != slotOf(first)) {
            second++;
        }
        Source s = new Source("/app/a.cfm");
        Log log = new Log(s);
        String a = "a";
        String b = "b";

        for (int i = 0; i < 50; i++) {
            log.hit(first, a);
            log.hit(second, b);
            log.hit(second, b);
        }

        assertEquals(50, hits("/app/a.cfm", first));
        assertEquals(100, hits("/app/a.cfm", second));
    }

    // ---- one test per reason the cache is dropped ---------------------------------------------------------------------------------

    @Test
    void aResetDropsTheCacheAndTheOldCaptureKeepsItsFigures() {
        Source s = new Source("/app/a.cfm");
        Log log = new Log(s);
        log.hit(5, "a");
        log.hit(5, "a");
        Recorder.State old = Recorder.state();
        LongAdder oldCounter = old.counter("/app/a.cfm", 5);

        Coverage.start(); // a new capture
        Recorder.active = true;
        int before = s.hashes.get();
        log.hit(5, "a");

        assertTrue(s.hashes.get() > before, "looked up again in the new capture");
        assertEquals(2, oldCounter.sum(), "a hit after the reset is not the old capture's");
        assertEquals(1, hits("/app/a.cfm", 5));
        assertNotSame(oldCounter, Recorder.state().counter("/app/a.cfm", 5));
    }

    @Test
    void aForgetDropsTheCacheSoTheNextHitCountsInTheFreshMap() {
        Source s = new Source("/app/a.cfm");
        Log log = new Log(s);
        log.hit(5, "a");
        log.hit(5, "a");
        LongAdder dropped = Recorder.state().counter("/app/a.cfm", 5);

        Recorder.state().forget("/app/a.cfm", Collections.<Class<?>>singletonList(PageB.class));
        log.hit(5, "a");

        assertEquals(2, dropped.sum(), "the counter that was dropped is not counted on");
        assertEquals(1, hits("/app/a.cfm", 5), "the hit after the forget is on the file's new counter");
    }

    @Test
    void aForgetOfAnotherFileAlsoDropsTheCacheAndNothingIsLost() {
        Source s = new Source("/app/a.cfm");
        Log log = new Log(s);
        log.hit(5, "a");
        Recorder.state().counter("/app/b.cfm", 1).increment();

        Recorder.state().forget("/app/b.cfm", Collections.<Class<?>>emptyList());
        log.hit(5, "a");

        assertEquals(2, hits("/app/a.cfm", 5));
    }

    @Test
    void aStatementDroppedForWantOfRoomGetsACounterOnceThereIsRoomAndNeverSitsInTheCache() {
        Recorder.setMaxEntries(1);
        Source s = new Source("/app/a.cfm");
        Log log = new Log(s);
        log.hit(1, "kept");
        for (int i = 0; i < 5; i++) {
            log.hit(2, "late");
        }
        assertEquals(5, Recorder.state().dropped());
        assertEquals(1, Recorder.state().entries());

        Recorder.setMaxEntries(10); // room: the budget state changes without a forget or a reset
        log.hit(2, "late");
        log.hit(2, "late");
        log.hit(1, "kept");

        assertEquals(2, hits("/app/a.cfm", 2), "counted for real from the moment there was room");
        assertEquals(2, hits("/app/a.cfm", 1));
        assertEquals(5, Recorder.state().dropped(), "and no more is dropped");
    }

    @Test
    void aStatementThatHadACounterKeepsCountingWhenTheBudgetIsSpentAfterwards() {
        Source s = new Source("/app/a.cfm");
        Log log = new Log(s);
        log.hit(1, "kept");
        Recorder.setMaxEntries(1);
        log.hit(2, "late");
        log.hit(1, "kept");

        assertEquals(2, hits("/app/a.cfm", 1));
        assertEquals(1, Recorder.state().dropped());
    }

    @Test
    void aRequestThatBeginsAndEndsOnTheLogSwitchesTheCacheEachTime() {
        Source s = new Source("/app/a.cfm");
        Log log = new Log(s);
        log.hit(5, "a");
        log.hit(5, "a");

        Requests.begin("r1", log.pc); // the log writes to the request's part now
        int before = s.hashes.get();
        log.hit(5, "a");
        log.hit(5, "a");
        log.hit(5, "a");
        assertTrue(s.hashes.get() > before, "the global counter in the cache is not the request's");
        assertEquals(2, hits("/app/a.cfm", 5), "the request's hits did not reach the global counter yet");
        int inRequest = s.hashes.get();
        log.hit(5, "a");
        assertEquals(inRequest, s.hashes.get(), "and the request's own counter is cached");

        assertTrue(Requests.end("r1"));
        before = s.hashes.get();
        log.hit(5, "a");

        assertTrue(s.hashes.get() > before, "back to the global counter: looked up again");
        assertEquals(4, Requests.view("r1").byPath("/app/a.cfm").get(5).longValue());
        assertEquals(2 + 4 + 1, hits("/app/a.cfm", 5), "the request's four were folded in at its end, and the last hit is global");
    }

    @Test
    void aPartThatEndsWhileTheLogStillHoldsItDropsTheCache() {
        Coverage.perRequestAuto(true);
        Source s = new Source("/app/a.cfm");
        Log log = new Log(s);
        log.hit(5, "a");
        log.hit(5, "a");
        Requests.Part part = log.requestPart();
        assertTrue(part != null);
        int before = s.hashes.get();
        log.hit(5, "a");
        assertEquals(before, s.hashes.get(), "cached for the part");

        part.end(); // as a timeout does, from any thread; the log still holds the part
        log.hit(5, "a");

        assertTrue(s.hashes.get() > before, "the part's epoch changed: looked up again");
    }

    @Test
    void releasingTheLogEndsItsRequestAndLetsGoOfWhatItRemembered() {
        Coverage.perRequestAuto(true);
        Source s = new Source("/app/a.cfm");
        Log log = new Log(s);
        log.hit(5, "a");
        Requests.Part part = log.requestPart();

        log.release();

        assertSame(null, log.requestPart());
        assertTrue(part.isEnded());
        assertEquals(1, hits("/app/a.cfm", 5), "folded into the capture");
        log.hit(5, "a"); // a log used after its release still works (globally, no new request: it tried to attach already)
        assertEquals(2, hits("/app/a.cfm", 5));
    }

    @Test
    void aClosureOfAnotherFileKeepsCountingByItsOwnPageClassThroughTheCache() {
        Source current = new Source("/app/a.cfm");
        Log log = new Log(current) {
            @Override
            protected Class<?> loadedClass(Object s) {
                return PageA.class; // the current template's page is A's
            }
        };

        for (int i = 0; i < 4; i++) {
            new PageB().statement(log, current, 7, "x"); // B's statement, run on behalf of A's template
        }
        new PageA().statement(log, current, 8, "y");
        new PageA().statement(log, current, 8, "y");

        assertEquals(4, Recorder.state().counter(PageB.class, 7).sum());
        assertEquals(0, hits("/app/a.cfm", 7));
        assertEquals(2, hits("/app/a.cfm", 8));
        assertEquals(0, Recorder.state().counter(PageA.class, 7).sum());
    }

    @Test
    void aPageSourceWhoseClassCannotBeLoadedIsNotRemembered() {
        Source s = new Source("/app/a.cfm");
        Log log = new Log(s) {
            @Override
            protected Class<?> loadedClass(Object source) {
                return null;
            }

            @Override
            protected boolean lookupsGivenUp(Object source) {
                return false;
            }
        };

        log.hit(5, "a");
        int before = s.hashes.get();
        log.hit(5, "a");

        assertTrue(s.hashes.get() > before, "the lookup of the class is still being retried: not cached");
        assertEquals(2, hits("/app/a.cfm", 5));
    }

    // ---- the CRC-32 of the source is the one of the recording (the stale-source rule) ----------------------------------------

    private static final String RECORDED = "a = 1;";

    private static String crc(String text) {
        return Recorder.crc32(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String file(Path dir, String name) throws Exception {
        Path file = dir.resolve(name);
        Files.writeString(file, RECORDED);
        return Recorder.canonical(file.toString());
    }

    @Test
    void theSourceIsReadAtTheFirstHitAndNotAgain(@TempDir Path dir) throws Exception {
        String path = file(dir, "a.cfm");
        Log log = new Log(new Source(path));
        assertNull(Recorder.state().source(path), "nothing recorded yet");

        log.hit(5, "a");
        Files.writeString(Path.of(path), "edited");
        log.hit(5, "a");
        log.hit(6, "b");

        assertEquals(crc(RECORDED), Recorder.state().source(path));

        Coverage.start();
        log.hit(5, "a");
        assertEquals(crc("edited"), Recorder.state().source(path), "a new capture reads it again");
    }

    @Test
    void aForgetDropsTheSourceAndTheNextHitReadsIt(@TempDir Path dir) throws Exception {
        String path = file(dir, "a.cfm");
        Log log = new Log(new Source(path));
        log.hit(5, "a");
        Files.writeString(Path.of(path), "edited");

        Recorder.state().forget(path, Collections.emptyList());
        assertNull(Recorder.state().source(path));
        log.hit(5, "a");

        assertEquals(crc("edited"), Recorder.state().source(path));
    }

    @Test
    void aRequestsFirstHitReadsTheSourceForItsCapture(@TempDir Path dir) throws Exception {
        String path = file(dir, "a.cfm");
        Log log = new Log(new Source(path));
        Requests.begin("crc", log.pc);
        log.hit(5, "a");
        Files.writeString(Path.of(path), "edited");
        Requests.end("crc"); // the part folds into the capture after the edit

        assertEquals(crc(RECORDED), Recorder.state().source(path));
    }

    @Test
    void theSourceOfStatementsKeptByPageClassIsTheRunningPages(@TempDir Path dir) throws Exception {
        String template = file(dir, "template.cfm");
        String closure = file(dir, "closure.cfc");
        Source current = new Source(template);
        Log log = new Log(current) {
            @Override
            protected String virtualPathOf(Object s) {
                return "StatementLogTest.java"; // what the class of the calling code names, as Lucee writes a mapping path
            }
        };
        log.pc.setRunning(new Source(closure));

        new PageB().statement(log, current, 7, "x"); // the closure's statement, run on behalf of the template

        assertEquals(crc(RECORDED), Recorder.state().source(closure));
        assertNull(Recorder.state().source(template));
    }

    @Test
    void aSourceThatCannotBeReadIsKeptAsUnknownAndTheHitCounts(@TempDir Path dir) {
        String path = Recorder.canonical(dir.resolve("gone.cfm").toString());
        new Log(new Source(path)).hit(5, "a");

        assertEquals("", Recorder.state().source(path));
        assertEquals(1, hits(path, 5));
    }

    @Test
    void aRecompileDropsTheSourceARequestKeptWithItsCounters(@TempDir Path dir) throws Exception {
        String path = file(dir, "a.cfm");
        Log log = new Log(new Source(path));
        Requests.begin("done", log.pc);
        log.hit(5, "a");
        Requests.end("done");

        Files.writeString(Path.of(path), "edited");
        Recorder.state().forget(path, Collections.emptyList());

        assertNull(Requests.view("done").source(path), "the report has no figure of the file left to have a source for");
        new Log(new Source(path)).hit(5, "a");
        assertEquals(crc("edited"), Recorder.state().source(path));
    }

    @Test
    void aRequestEndingAfterARecompileDoesNotBringTheOldSourceBack(@TempDir Path dir) throws Exception {
        String path = file(dir, "a.cfm");
        Log log = new Log(new Source(path));
        Requests.begin("run", log.pc);
        log.hit(5, "a");
        Files.writeString(Path.of(path), "edited");
        Recorder.state().forget(path, Collections.emptyList());
        Requests.end("run"); // ends before the file runs again

        assertNull(Recorder.state().source(path), "nothing of the file is left in the capture");
        new Log(new Source(path)).hit(5, "a");
        assertEquals(crc("edited"), Recorder.state().source(path), "the next run is of the new source");
    }

    // ---- a first hit racing recompile() ----------------------------------------------------------------------------------------

    /** A forget() of the file from another thread, started between the note of the source and what goes with it: it waits, or runs through. */
    private static final class Racing extends Log {
        private final String path;
        Thread forget;

        Racing(String path) {
            super(new Source(path));
            this.path = path;
        }

        @Override
        void sourceNoted() {
            if (forget == null) {
                Recorder.State state = Recorder.state();
                forget = new Thread(() -> state.forget(path, Collections.emptyList()));
                forget.start();
                try {
                    forget.join(500);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    @Test
    void aForgetDuringARequestsFirstHitDoesNotLeaveTheRequestTheSource(@TempDir Path dir) throws Exception {
        String path = file(dir, "a.cfm");
        Racing log = new Racing(path);
        Requests.begin("race", log.pc);
        log.hit(5, "a");
        log.forget.join();

        assertTrue(Requests.view("race").byPath(path).isEmpty(), "the forget dropped the figure");
        assertNull(Requests.view("race").source(path), "and the source with it");
        Files.writeString(Path.of(path), "edited");
        log.hit(5, "a");
        assertEquals(crc("edited"), Requests.view("race").source(path));
    }

    @Test
    void aForgetDuringAFirstHitDoesNotLeaveACounterWithoutItsSource(@TempDir Path dir) throws Exception {
        String path = file(dir, "a.cfm");
        Racing log = new Racing(path);
        log.hit(5, "a");
        log.forget.join();

        log.hit(5, "a");

        assertEquals(1, hits(path, 5));
        assertEquals(crc(RECORDED), Recorder.state().source(path), "a counter has the source it belongs to");
    }

    @Test
    void aFileWhoseSourceHadNoRoomIsUnknownNotCurrent(@TempDir Path dir) throws Exception {
        String first = file(dir, "a.cfm");
        String second = file(dir, "b.cfm");
        Class<?> page = PageClasses.page("pages.NoRoom", 5);
        Coverage.setMaxEntries(1);
        try {
            new Log(new Source(first)).hit(5, "a");
            Log log = new Log(new Source(second));
            Requests.begin("full", log.pc); // a request has a budget of its own
            log.hit(5, "a");
            Requests.end("full");

            assertEquals("", Coverage.pageHitsOf(java.util.List.of(page), second, 0, "full").getCrc32());
        } finally {
            Coverage.setMaxEntries(0);
        }
    }

    @Test
    void aClassWhoseSourceCannotBeToldIsMarked(@TempDir Path dir) throws Exception {
        Source current = new Source(file(dir, "template.cfm"));
        Log log = new Log(current) {
            @Override
            protected String virtualPathOf(Object s) {
                return "another";
            }
        };

        new PageB().statement(log, current, 7, "x");

        assertEquals("", Recorder.state().classPath(PageB.class));
        assertEquals(1, Recorder.state().counter(PageB.class, 7).sum());
    }

    // ---- an explicit request that is never ended is ended by the release of its log --------------------------------------------------

    @Test
    void aRequestNeverEndedEndsWhenItsLogIsReleased() {
        Log log = new Log(new Source("/app/a.cfm"));
        Requests.begin("open", log.pc);
        log.hit(5, "a");
        assertTrue(Requests.view("open").live());
        log.released(); // Lucee releases the page context: normal end, abort, timeout and error all come here
        assertTrue(!Requests.view("open").live());
        assertEquals(1, Requests.view("open").byPath("/app/a.cfm").get(5).longValue());
        assertEquals(1, hits("/app/a.cfm", 5));
    }

    @Test
    void aRequestNeverEndedEndsWhenItsLogIsReleasedByAnotherThread() throws Exception {
        Log log = new Log(new Source("/app/a.cfm"));
        Requests.begin("timeout", log.pc);
        log.hit(5, "a");
        Thread t = new Thread(log::released);
        t.start();
        t.join();
        assertTrue(!Requests.view("timeout").live());
        assertEquals(1, hits("/app/a.cfm", 5));
    }

    @Test
    void aRequestBegunWithoutAPageContextUsesTheLogOfTheThreadAndEndsWithIt() {
        Log log = new Log(new Source("/app/a.cfm"));
        Requests.begin("outer", log.pc);
        Requests.begin("inner", null); // no page context: the log of the request this thread is in
        log.hit(5, "a");
        log.released();
        assertTrue(!Requests.view("outer").live());
        assertTrue(!Requests.view("inner").live());
    }

    @Test
    void beginWithoutAnyLogFailsInsteadOfLeavingAnOpenRequest() {
        Requests.clearForTests();
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () -> Requests.begin("nowhere", null));
        assertEquals(0, Requests.kept());
    }

    @Test
    void theOldestOpenRequestEndsIntoTheFinishedReportsOverTheLimit() {
        System.setProperty("lucee.coverage.maxLiveRequests", "2");
        try {
            Log a = new Log(new Source("/app/a.cfm"));
            Log b = new Log(new Source("/app/a.cfm"));
            Log c = new Log(new Source("/app/a.cfm"));
            Requests.begin("r-a", a.pc);
            a.hit(5, "a");
            Requests.begin("r-b", b.pc);
            Requests.begin("r-c", c.pc);
            assertTrue(!Requests.view("r-a").live(), "the oldest was ended");
            assertEquals(1, Requests.view("r-a").byPath("/app/a.cfm").get(5).longValue(), "and its report is kept");
            assertTrue(Requests.view("r-b").live());
            assertTrue(Requests.view("r-c").live());
            a.released();
            b.released();
            c.released();
        } finally {
            System.clearProperty("lucee.coverage.maxLiveRequests");
        }
    }

    // ---- hits racing a reset, a forget and the beginning and end of requests ------------------------------------------------------

    @Test
    void hitsRacingResetsForgetsAndRequestsLandOnlyInTheLiveCaptureAndNeverInAnother() throws Exception {
        final int workers = 4;
        final int statements = 24;
        final Source[] sources = new Source[workers];
        final Log[] logs = new Log[workers];
        for (int w = 0; w < workers; w++) {
            sources[w] = new Source("/app/w" + w + ".cfm");
            logs[w] = new Log(sources[w]);
        }
        final String[] ids = new String[statements];
        for (int i = 0; i < statements; i++) {
            ids[i] = "id" + i;
        }
        final AtomicBoolean stop = new AtomicBoolean();
        final List<Throwable> failures = Collections.synchronizedList(new ArrayList<>());

        // phase 1: the workers hit (two of them inside explicit requests that begin and end), another thread resets, forgets and starts captures
        List<Thread> threads = new ArrayList<>();
        for (int w = 0; w < workers; w++) {
            final int me = w;
            Thread t = new Thread(() -> {
                try {
                    int n = 0;
                    while (!stop.get()) {
                        boolean request = me >= 2 && n % 7 == 0;
                        String id = "req-" + me + "-" + n;
                        if (request) {
                            try {
                                Requests.begin(id, logs[me].pc);
                            } catch (IllegalStateException e) {
                                request = false;
                            }
                        }
                        for (int i = 0; i < statements; i++) {
                            logs[me].hit(i + 1, ids[i]);
                        }
                        if (request && !Requests.end(id)) {
                            logs[me].release(); // a reset forgot the request: Lucee's release ends what is left
                            logs[me] = new Log(sources[me]); // Lucee never uses a released log again
                        }
                        n++;
                    }
                } catch (Throwable t1) {
                    failures.add(t1);
                }
            });
            threads.add(t);
            t.start();
        }
        Thread controller = new Thread(() -> {
            try {
                int n = 0;
                while (!stop.get()) {
                    switch (n++ % 3) {
                        case 0:
                            Coverage.start();
                            Recorder.active = true;
                            break;
                        default:
                            Recorder.state().forget("/app/w" + (n % workers) + ".cfm", Collections.<Class<?>>emptyList());
                    }
                    Thread.sleep(1);
                }
            } catch (Throwable t1) {
                failures.add(t1);
            }
        });
        controller.start();
        Thread.sleep(600);
        stop.set(true);
        for (Thread t : threads) {
            t.join();
        }
        controller.join();
        assertTrue(failures.isEmpty(), "no thread failed: " + failures);
        for (int w = 0; w < workers; w++) {
            logs[w].release(); // as Lucee does with the page context at the end of a request
            logs[w] = new Log(sources[w]);
        }

        // phase 2, quiet: a fresh capture, then a forget of one file in the middle, with the caches full of counters of every earlier generation
        Recorder.State before = Recorder.state();
        Map<String, Long> snapshot = new HashMap<>();
        for (int w = 0; w < workers; w++) {
            for (int i = 0; i < statements; i++) {
                snapshot.put(w + ":" + i, before.counter("/app/w" + w + ".cfm", i + 1).sum());
            }
        }
        Coverage.start();
        Recorder.active = true;
        Recorder.State live = Recorder.state();
        assertNotSame(before, live);
        final int rounds = 10;
        runRounds(logs, ids, rounds);
        Recorder.state().forget("/app/w0.cfm", Collections.<Class<?>>emptyList());
        runRounds(logs, ids, rounds);

        for (int w = 0; w < workers; w++) {
            for (int i = 0; i < statements; i++) {
                long expected = w == 0 ? rounds : 2L * rounds; // w0's first rounds went with the forget
                assertEquals(expected, live.counter("/app/w" + w + ".cfm", i + 1).sum(), "worker " + w + " statement " + i + " in the live capture");
                assertEquals(snapshot.get(w + ":" + i), before.counter("/app/w" + w + ".cfm", i + 1).sum(), "the earlier capture did not move");
            }
        }
        // and per request, the same way: exactly what the request's own thread did
        for (int w = 2; w < workers; w++) {
            String id = "final-" + w;
            Requests.begin(id, logs[w].pc);
            runRounds(new Log[] {logs[w]}, ids, rounds);
            Requests.end(id);
            for (int i = 0; i < statements; i++) {
                assertEquals(rounds, Requests.view(id).byPath("/app/w" + w + ".cfm").get(i + 1).longValue());
            }
            logs[w].release();
        }
    }

    private static void runRounds(Log[] logs, String[] ids, int rounds) throws Exception {
        CountDownLatch go = new CountDownLatch(1);
        List<Thread> threads = new ArrayList<>();
        for (Log log : logs) {
            Thread t = new Thread(() -> {
                try {
                    go.await();
                } catch (InterruptedException e) {
                    return;
                }
                for (int r = 0; r < rounds; r++) {
                    for (int i = 0; i < ids.length; i++) {
                        log.hit(i + 1, ids[i]);
                    }
                }
            });
            threads.add(t);
            t.start();
        }
        go.countDown();
        for (Thread t : threads) {
            t.join();
        }
    }
}
