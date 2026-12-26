package io.github.xdecock.luceecoverage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.ref.WeakReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Threads that outlive their request: the request completes without them, their counters are read where they are. */
class DetachedThreadTest {

    private static final String PATH = "/app/user.cfm";

    @BeforeEach
    @AfterEach
    void clean() {
        System.clearProperty("lucee.coverage.maxDetachedThreads");
        Requests.clearForTests();
        Recorder.active = false;
        Coverage.start();
    }

    private static long global(int position) {
        Requests.lockRead();
        try {
            long running = Requests.addsRunning() ? Requests.liveByPath(PATH).getOrDefault(position, 0L) : 0L;
            return Recorder.state().counter(PATH, position).sum() + running;
        } finally {
            Requests.unlockRead();
        }
    }

    private static long inRequest(String id, int position) {
        return Requests.view(id).byPath(PATH).getOrDefault(position, 0L);
    }

    @Test
    void aThreadThatNeverEndsDoesNotHoldItsRequestAndIsReadWhereItIs() {
        RequestTasksTest.Page page = new RequestTasksTest.Page();
        Requests.begin("r", page);
        RequestTasksTest.Task thread = new RequestTasksTest.Task(page.log);
        Requests.Part part = Requests.attach(thread);
        part.cell(PATH, 7).inc();
        Requests.end("r");

        assertEquals(false, Requests.view("r").live(), "the request is complete");
        assertEquals(0, Requests.running());
        assertEquals(1, Requests.view("r").threadsRunning());
        assertEquals(1, inRequest("r", 7));
        assertEquals(1, global(7));
        part.cell(PATH, 7).inc(); // it goes on
        assertEquals(2, inRequest("r", 7));
        assertEquals(2, global(7), "seen globally while it runs, with no stop()");
        Requests.withThreads(false);
        assertEquals(0, inRequest("r", 7), "left out on demand: its counters are its own");
    }

    @Test
    void aThreadThatEndsIsFoldedOnceAndAddedToTheReportIfItIsStillThere() {
        RequestTasksTest.Page page = new RequestTasksTest.Page();
        Requests.begin("r", page);
        RequestTasksTest.Task thread = new RequestTasksTest.Task(page.log);
        Requests.attach(thread).cell(PATH, 7).inc();
        Requests.end("r");
        String running = Requests.view("r").stamp();
        Requests.released(thread);
        assertEquals(0, Requests.threadsRunning());
        assertEquals(1, inRequest("r", 7));
        assertEquals(1, global(7), "folded once");
        assertNotEquals(running, Requests.view("r").stamp());
    }

    @Test
    void aThreadThatStartsAfterTheRequestIsOverIsStillItsRequests() {
        RequestTasksTest.Page page = new RequestTasksTest.Page();
        Requests.begin("r", page);
        RequestTasksTest.Task thread = new RequestTasksTest.Task(page.log); // spawned here, not yet running
        Requests.end("r");
        String before = Requests.view("r").stamp();
        Requests.begin("unrelated", page);
        Requests.attach(thread).cell(PATH, 7).inc();
        Requests.released(thread);
        assertEquals(1, inRequest("r", 7));
        assertEquals(0, inRequest("unrelated", 7));
        assertEquals(1, global(7));
        assertNotEquals(before, Requests.view("r").stamp(), "a caller that kept an analysis works it out again");
    }

    @Test
    void aThreadThatNeverStartsHoldsNothing() {
        RequestTasksTest.Page page = new RequestTasksTest.Page();
        Requests.begin("r", page);
        new RequestTasksTest.Task(page.log);
        Requests.end("r");
        assertEquals(false, Requests.view("r").live());
        assertEquals(0, Requests.threadsRunning());
    }

    @Test
    void releasingTheReportKeepsTheThreadGlobalAndDropsTheReport() throws InterruptedException {
        RequestTasksTest.Page page = new RequestTasksTest.Page();
        Requests.begin("r", page);
        RequestTasksTest.Task thread = new RequestTasksTest.Task(page.log);
        Requests.Part part = Requests.attach(thread);
        part.cell(PATH, 7).inc();
        Requests.end("r");
        Requests.release("r");
        assertEquals(0, part.request.report.held(), "the parent's counters are let go");
        assertTrue(part.request.report.byPath.isEmpty());
        part.cell(PATH, 7).inc();
        assertEquals(2, global(7));
        Requests.released(thread);
        assertEquals(2, global(7));
        assertTrue(part.request.report.byPath.isEmpty(), "nothing is merged into a released report");
    }

    @Test
    void reusingTheIdReleasesTheReportTheThreadWouldFeed() {
        RequestTasksTest.Page page = new RequestTasksTest.Page();
        Requests.begin("r", page);
        RequestTasksTest.Task thread = new RequestTasksTest.Task(page.log);
        Requests.Part part = Requests.attach(thread);
        part.cell(PATH, 7).inc();
        Requests.end("r");
        Requests.begin("r", page); // the id again, while the first request's thread is still running
        assertEquals(0, part.request.report.held(), "the replaced report is let go");
        assertTrue(part.request.report.byPath.isEmpty());
        part.cell(PATH, 7).inc();
        Requests.released(thread);
        Requests.end("r");
        assertEquals(2, global(7));
        assertEquals(0, inRequest("r", 7), "the new request has none of it");
        assertTrue(part.request.report.byPath.isEmpty(), "nothing is merged into a replaced report");
    }

    @Test
    void releasingTheReportLetsGoOfWhatItsParentRecordedToo() {
        RequestTasksTest.Page page = new RequestTasksTest.Page();
        Requests.begin("r", page);
        Requests.current().cell(PATH, 9).inc();
        Requests.Part part = Requests.attach(new RequestTasksTest.Task(page.log));
        part.cell(PATH, 7).inc();
        Requests.end("r");
        assertEquals(1, part.request.report.held());
        Requests.release("r");
        assertEquals(0, part.request.report.held());
        assertTrue(part.request.report.byPath.isEmpty());
    }

    @Test
    void aNewCaptureDoesNotLeaveTheThreadHoldingTheEarlierReport() {
        RequestTasksTest.Page page = new RequestTasksTest.Page();
        Requests.begin("r", page);
        Requests.current().cell(PATH, 9).inc();
        Requests.Part part = Requests.attach(new RequestTasksTest.Task(page.log));
        part.cell(PATH, 7).inc();
        Requests.end("r");
        Coverage.start();
        assertEquals(0, part.request.report.held());
        assertTrue(part.request.report.byPath.isEmpty());
    }

    @Test
    void aNewCaptureSendsTheThreadToTheGlobalCounters() {
        RequestTasksTest.Page page = new RequestTasksTest.Page();
        Requests.begin("r", page);
        RequestTasksTest.Task thread = new RequestTasksTest.Task(page.log);
        Requests.Part part = Requests.attach(thread);
        Requests.end("r");
        Coverage.start();
        assertTrue(part.isEnded(), "its log records into the new capture from its next statement");
        assertNull(Requests.unended(part.prev));
        assertEquals(0, Requests.threadsRunning());
        assertEquals(false, Requests.on);
    }

    @Test
    void stopCountsADetachedThreadOnce() {
        RequestTasksTest.Page page = new RequestTasksTest.Page();
        Requests.begin("r", page);
        RequestTasksTest.Task thread = new RequestTasksTest.Task(page.log);
        Requests.attach(thread).cell(PATH, 7).inc();
        Requests.end("r");
        Coverage.stop();
        assertEquals(1, global(7));
        Requests.released(thread);
        assertEquals(1, global(7));
    }

    /** In the automatic mode a thread begun outside any request must not be a request that runs for as long as it does. */
    @Test
    void aThreadThatNoRequestStartedIsABackgroundOneFromTheStart() {
        RequestTasksTest.Task thread = new RequestTasksTest.Task(null); // no page context of a request is its parent
        Coverage.perRequestAuto(true);
        Requests.Part part = Requests.attach(thread);
        part.cell(PATH, 7).inc();
        assertEquals(0, Requests.running());
        assertEquals(1, Requests.threadsRunning());
        assertEquals(1, global(7));
        Coverage.start();
        assertTrue(part.isEnded(), "a new capture gets what it runs next");
        assertEquals(0, Requests.threadsRunning());
        Requests.released(thread);
    }

    @Test
    void whatARunningThreadCouldNotRecordIsInTheDroppedHits() {
        System.setProperty("lucee.coverage.maxRequestEntries", "1");
        try {
            RequestTasksTest.Page page = new RequestTasksTest.Page();
            Requests.begin("r", page);
            Requests.Part part = Requests.attach(new RequestTasksTest.Task(page.log));
            part.cell(PATH, 7).inc();
            part.cell(PATH, 8).inc(); // over the budget
            Requests.end("r");
            assertEquals(1, Coverage.droppedHits());
            assertEquals(1, Coverage.droppedHits("r"));
        } finally {
            System.clearProperty("lucee.coverage.maxRequestEntries");
        }
    }

    @Test
    void aNegativeThreadCapKeepsNoDetachedThread() {
        System.setProperty("lucee.coverage.maxDetachedThreads", "-1");
        RequestTasksTest.Page page = new RequestTasksTest.Page();
        Requests.begin("r", page);
        Requests.attach(new RequestTasksTest.Task(page.log)).cell(PATH, 7).inc();
        Requests.end("r");
        assertEquals(0, Requests.threadsRunning());
        assertEquals(1, global(7), "folded, not lost");
    }

    /** What an evicted report gave back is counted once, or younger reports would go with it. */
    @Test
    void evictingAReportWithAThreadEvictsNoMoreThanNeeded() {
        Recorder.setMaxEntries(4);
        try {
            RequestTasksTest.Page page = new RequestTasksTest.Page();
            for (String id : new String[] {"a", "b", "c"}) {
                Requests.begin(id, page);
                Requests.current().cell(PATH, 1).inc();
                Requests.current().cell(PATH, 2).inc();
                if (id.equals("a")) {
                    Requests.attach(new RequestTasksTest.Task(page.log)).cell(PATH, 3);
                }
                Requests.end(id);
            }
            assertEquals(java.util.List.of("b", "c"), Requests.ids());
        } finally {
            Recorder.setMaxEntries(0);
        }
    }

    @Test
    void theCountOfThreadsIsBounded() {
        System.setProperty("lucee.coverage.maxDetachedThreads", "2");
        Coverage.perRequestAuto(true);
        RequestTasksTest.Page page = new RequestTasksTest.Page();
        Requests.begin("r", page);
        Requests.Part[] parts = new Requests.Part[4];
        for (int i = 0; i < parts.length; i++) {
            parts[i] = Requests.attach(new RequestTasksTest.Task(page.log));
            parts[i].cell(PATH, 7).inc();
        }
        Requests.end("r");
        assertEquals(2, Requests.threadsRunning());
        assertEquals(4, global(7), "the ones over the cap are folded, not lost");
    }

    @Test
    void theRequestOfADetachedThreadThatIsReleasedCanBeCollected() throws InterruptedException {
        WeakReference<Requests.Part> root = spawnAndRelease();
        for (int i = 0; i < 100 && root.get() != null; i++) {
            System.gc();
            Thread.sleep(10);
        }
        assertNull(root.get(), "the thread does not keep its parent's part");
        assertEquals(1, Requests.threadsRunning());
    }

    /** A task whose first statement is still to come keeps what it remembers of its spawner, never the released report. */
    @Test
    void aThreadThatHasNotRunDoesNotKeepTheReleasedReport() throws InterruptedException {
        WeakReference<Requests.Part> root = releaseBeforeTheThreadRuns();
        for (int i = 0; i < 100 && root.get() != null; i++) {
            System.gc();
            Thread.sleep(10);
        }
        assertNull(root.get());
        assertNull(Requests.attach(keptRunning), "and it is still a thread of a released request");
    }

    private static WeakReference<Requests.Part> releaseBeforeTheThreadRuns() {
        RequestTasksTest.Page page = new RequestTasksTest.Page();
        Requests.begin("outer", page);
        Requests.begin("r", page);
        Requests.Part root = Requests.current();
        keptRunning = new RequestTasksTest.Task(page.log);
        Requests.end("r");
        Requests.release("r");
        Requests.end("outer");
        return new WeakReference<>(root);
    }

    @Test
    void aReleasedReportTakesNoMoreSources() {
        RequestTasksTest.Page page = new RequestTasksTest.Page();
        Requests.begin("r", page);
        Requests.Part part = Requests.attach(new RequestTasksTest.Task(page.log));
        Recorder.State.Source source = Recorder.state().noteSource(PATH);
        Requests.end("r");
        Requests.release("r");
        part.request.noteSource(PATH, source);
        assertTrue(part.request.sources.isEmpty());
    }

    @Test
    void aBackgroundThreadTakesNoFinishedReportsPlaceWhileItRuns() {
        System.setProperty("lucee.coverage.maxRequests", "1");
        try {
            RequestTasksTest.Page page = new RequestTasksTest.Page();
            Requests.begin("r", page);
            Requests.end("r");
            Coverage.perRequestAuto(true);
            RequestTasksTest.Task thread = new RequestTasksTest.Task(null);
            Requests.attach(thread).cell(PATH, 7).inc();
            assertTrue(Requests.ids().contains("r"), "ids: " + Requests.ids());
            Requests.released(thread);
            assertEquals(1, Requests.ids().size(), "over, it counts like any finished one: " + Requests.ids());
            assertTrue(!Requests.ids().contains("r"));
        } finally {
            System.clearProperty("lucee.coverage.maxRequests");
        }
    }

    private static RequestTasksTest.Task keptRunning;

    private static WeakReference<Requests.Part> spawnAndRelease() {
        RequestTasksTest.Page page = new RequestTasksTest.Page();
        Requests.begin("outer", page);
        Requests.begin("r", page);
        Requests.Part root = Requests.current();
        keptRunning = new RequestTasksTest.Task(page.log);
        Thread its = new Thread(() -> Requests.attach(keptRunning)); // its own thread, as a cfthread has: nothing of this one is bound there
        its.start();
        try {
            its.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        Requests.end("r");
        Requests.release("r");
        Requests.end("outer");
        return new WeakReference<>(root);
    }
}
