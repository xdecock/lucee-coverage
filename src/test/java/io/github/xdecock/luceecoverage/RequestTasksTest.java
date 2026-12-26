package io.github.xdecock.luceecoverage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The tasks a request starts (cfthread, a parallel loop): logs of their own that join its request. */
class RequestTasksTest {

    @BeforeEach
    @AfterEach
    void clean() {
        Requests.clearForTests();
        Recorder.active = false;
        Coverage.start();
    }

    @Test
    void twoTasksAttachingAtOnceThroughAParentWithoutAPartShareOneRequest() throws Exception {
        Coverage.perRequestAuto(true);
        CountDownLatch both = new CountDownLatch(2);
        Box parent = new Box(null) {
            @Override
            public Requests.Part requestPart() {
                Requests.Part p = super.requestPart();
                if (p == null) { // hold both tasks between the read and the write, when the code lets them both in
                    both.countDown();
                    try {
                        both.await(500, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                return p;
            }
        };
        Box one = new Box(parent);
        Box two = new Box(parent);
        Thread a = new Thread(() -> Requests.attach(one));
        Thread b = new Thread(() -> Requests.attach(two));
        a.start();
        b.start();
        a.join();
        b.join();
        assertEquals(1, Requests.ids().size(), "requests: " + Requests.ids());
        Requests.released(one);
        Requests.released(two);
        Requests.released(parent);
        assertEquals(0, Requests.running(), "no part is left orphaned");
    }

    private static final String PATH = "/app/user.cfm";

    private static long global(int position) {
        return Recorder.state().counter(PATH, position).sum();
    }

    /** A request {@code id} whose task has counted position 7 and is still running when the request is ended. */
    private static Box outlivingTask(String id) {
        Page parent = new Page();
        Box task = new Box(parent.log);
        Requests.begin(id, parent);
        Requests.attach(task).cell(PATH, 7).inc();
        Requests.end(id);
        return task;
    }

    @Test
    void aRequestDoesNotWaitForATaskStillRunning() {
        Box task = outlivingTask("r");
        assertEquals(0, Requests.running());
        assertEquals(1, Requests.threadsRunning());
        assertEquals(false, Requests.view("r").live());
        assertEquals(true, Requests.on, "its task still needs the logs to look for requests (jumps, its own tasks)");
        Requests.released(task);
        assertEquals(0, Requests.threadsRunning());
        assertEquals(false, Requests.on);
        assertEquals(1, Requests.view("r").byPath(PATH).get(7));
    }

    @Test
    void stopCountsATaskWhoseRequestWasReleasedOrItsIdUsedAgain() {
        outlivingTask("r");
        Requests.release("r");
        outlivingTask("s");
        Requests.begin("s", new Page());
        Coverage.stop();
        assertEquals(2, global(7));
    }

    @Test
    void aRequestThatOnlyWaitsForItsTasksDoesNotCountAsOpenForTheCap() {
        System.setProperty("lucee.coverage.maxLiveRequests", "2");
        try {
            outlivingTask("a");
            Requests.begin("b", new Page());
            Requests.Part b = Requests.current();
            Requests.begin("c", new Page());
            assertEquals(false, b.isEnded(), "b is one of two open requests: not ended to make room");
        } finally {
            System.clearProperty("lucee.coverage.maxLiveRequests");
        }
    }

    @Test
    void aRecompileDropsTheFileFromRunningPartsAndReports() {
        Box task = outlivingTask("r");
        Requests.Part running = task.requestPart();
        Object template = new Object();
        running.cache(template, "1", 7, running.cell(PATH, 7));
        outlivingTask("done");
        int epoch = running.epoch();
        Recorder.state().forget(PATH, java.util.Collections.emptyList());
        assertEquals(false, epoch == running.epoch(), "a log drops what it remembered for the part");
        assertEquals(null, running.site(template, "1", 7), "the remembered counter is gone too");
        Requests.released(task);
        assertEquals(true, Requests.view("r").byPath(PATH).isEmpty());
        assertEquals(true, Requests.view("done").byPath(PATH).isEmpty());
        assertEquals(0, global(7), "a part ending later does not bring them back");
    }

    @Test
    void aRequestEndedFromAnotherThreadIsNoLongerTheCurrentOneOfItsThread() throws Exception {
        Page page = new Page();
        Requests.begin("outer", page);
        Requests.begin("inner", page);
        Thread other = new Thread(() -> Requests.end("inner"));
        other.start();
        other.join();
        assertEquals("outer", Requests.currentId());
        other = new Thread(() -> Requests.end("outer"));
        other.start();
        other.join();
        assertEquals("", Requests.currentId());
    }

    @Test
    void endingARequestAgainOrUnderALaterOneLeavesTheProbesOnTheOneBeingWritten() {
        Page page = new Page();
        Requests.begin("outer", page);
        Requests.begin("a", page);
        Requests.begin("b", page);
        Requests.end("a"); // b is open on top of it
        assertEquals("b", Requests.currentId());
        Requests.end("b");
        assertEquals("outer", Requests.currentId());
        Requests.begin("c", page);
        Requests.end("a"); // a second time
        assertEquals("c", Requests.currentId());
        Requests.end("c");
        assertEquals("outer", Requests.currentId());
        Requests.released(page.log);
    }

    @Test
    void aTaskJoinsTheRequestRunningWhenItWasStartedThoughItsParentServesAnotherByThen() {
        Page parent = new Page();
        Requests.begin("r", parent);
        Task first = new Task(parent.log); // made on the request's thread, which is what starts it
        Requests.Part before = Requests.attach(first); // keeps the request running
        Task late = new Task(parent.log);
        Requests.end("r");
        Requests.begin("unrelated", parent); // the parent page context is in use again
        assertEquals(before.request, Requests.attach(late).request);
        Requests.released(first);
        Requests.released(late);
        Requests.released(parent.log);
    }

    @Test
    void aTaskWhoseRequestIsOverIsItsOwnAndOneStartedOutsideIsNobodys() {
        Page parent = new Page();
        Requests.begin("r", parent);
        Task late = new Task(parent.log);
        Requests.end("r");
        Task early = new Task(parent.log); // no request is running
        Requests.begin("unrelated", parent);
        assertEquals("r", Requests.attach(late).request.id, "the request it was started in");
        assertEquals(null, Requests.attach(early));
        Requests.released(late);
        Requests.released(parent.log);
    }

    @Test
    void aTaskDoesNotTakeALogMadeAfterItForItsParents() {
        Coverage.perRequestAuto(true);
        Task task = new Task(null) {
            @Override
            public Requests.Holder parentHolder() {
                return reused;
            }
        };
        reused = new Task(null); // the parent's page context, initialised again
        Requests.Part other = Requests.attach(reused);
        assertEquals(false, other.request == Requests.attach(task).request);
        Requests.released(task);
        Requests.released(reused);
    }

    private Task reused;

    /** The log of a task, which remembers where it was made, as the recorders' logs do. */
    static class Task extends Box {
        private final Requests.Origin origin = Requests.Origin.here();

        Task(Requests.Holder parent) {
            super(parent);
        }

        @Override
        public Requests.Origin origin() {
            return origin;
        }

        @Override
        public boolean isTask() {
            return true;
        }
    }

    @Test
    void anotherPageContextOnTheThreadOfAnExplicitRequestIsPartOfIt() {
        Page page = new Page();
        Requests.begin("r", page);
        Requests.Part outer = Requests.current();
        Box nested = new Nested(); // cfinternalRequest: no parent page context, made on the thread inside the request
        Box before = new Nested(); // made inside it too, first used after its end
        Requests.Part inner = Requests.attach(nested);
        assertEquals(outer.request, inner.request);
        assertEquals(inner, Requests.current());
        Requests.released(nested);
        assertEquals(outer, Requests.current());
        Requests.end("r");
        assertEquals(null, Requests.attach(before), "after its end the thread is in no request");
    }

    @Test
    void aLogMadeBeforeAnExplicitRequestIsNotTakenIntoIt() {
        Box older = new Nested();
        Requests.begin("r", new Page());
        assertEquals(null, Requests.attach(older));
        Requests.end("r");
    }

    /** A log that remembers where it was made and has no parent. */
    static final class Nested extends Box {
        private final Requests.Origin origin = Requests.Origin.here();

        Nested() {
            super(null);
        }

        @Override
        public Requests.Origin origin() {
            return origin;
        }
    }

    @Test
    void aReportExpiresThoughNoOtherRequestFinishes() throws Exception {
        System.setProperty("lucee.coverage.requestTtl", "1");
        try {
            Page page = new Page();
            Requests.begin("r", page);
            Requests.end("r");
            assertEquals(true, Requests.view("r").known());
            Thread.sleep(1100);
            assertEquals(false, Requests.ids().contains("r"));
            assertEquals(false, Requests.view("r").known());
        } finally {
            System.clearProperty("lucee.coverage.requestTtl");
        }
    }

    @Test
    void aRecompileGivesTheRequestItsBudgetBack() {
        System.setProperty("lucee.coverage.maxRequestEntries", "1");
        try {
            Page page = new Page();
            Requests.begin("r", page);
            Requests.Part part = Requests.current();
            part.cell(PATH, 7).inc();
            Recorder.state().forget(PATH, java.util.Collections.emptyList());
            part.cell(PATH, 8).inc();
            Requests.end("r");
            assertEquals(1, Requests.view("r").byPath(PATH).get(8));
            assertEquals(1, Requests.view("r").entries());
        } finally {
            System.clearProperty("lucee.coverage.maxRequestEntries");
        }
    }

    @Test
    void aTaskStillJoinsALiveRequestAfterTheAutomaticModeIsOff() {
        Coverage.perRequestAuto(true);
        Box parent = new Box(null);
        Requests.attach(parent);
        Coverage.perRequestAuto(false);
        assertEquals(true, Requests.on, "a part still runs: the logs of its tasks must look for it");
        Box task = new Box(parent);
        assertEquals(parent.requestPart().request, Requests.attach(task).request);
        Requests.released(task);
        Requests.released(parent);
        assertEquals(false, Requests.on);
    }

    @Test
    void switchingTheAutomaticModeOnIsANewGeneration() {
        int before = Requests.autoGeneration();
        Coverage.perRequestAuto(true);
        int on = Requests.autoGeneration();
        assertEquals(false, before == on, "a log that could not attach tries again");
        Coverage.perRequestAuto(true);
        assertEquals(on, Requests.autoGeneration());
    }

    @Test
    void releasingAnOpenRequestKeepsItsIdUntilItEnds() {
        Page page = new Page();
        Requests.begin("r", page);
        Requests.current().cell(PATH, 7).inc();
        Requests.release("r");
        assertThrows(IllegalStateException.class, () -> Requests.begin("r", new Page()), "the id is still in use");
        Requests.end("r");
        assertEquals(false, Requests.view("r").known(), "and no report is kept of it");
        assertEquals(1, global(7), "what it ran still counts");
        Requests.begin("r", new Page());
        Requests.end("r");
        assertEquals(true, Requests.view("r").known());
    }

    @Test
    void aReleasedLogIsGivenNoPartByATaskThatComesLater() {
        Coverage.perRequestAuto(true);
        Box parent = new Box(null);
        Requests.released(parent);
        Box task = new Box(parent);
        Requests.attach(task);
        assertEquals(null, parent.requestPart(), "nothing would end it");
        Requests.released(task);
        assertEquals(0, Requests.running());
    }

    @Test
    void anAutomaticRequestIsKnownToEndRequest() {
        Coverage.perRequestAuto(true);
        Box log = new Box(null);
        String id = Requests.attach(log).request.id;
        assertEquals(true, Requests.end(id), "false is for an unknown id");
        assertEquals(true, Requests.view(id).live(), "and it goes on");
        Requests.released(log);
    }

    @Test
    void theBudgetOfARequestIsNoMoreThanThatOfTheReports() {
        System.setProperty("lucee.coverage.maxRequestEntries", String.valueOf(Integer.MAX_VALUE));
        try {
            assertEquals(Recorder.maxEntries(), Requests.maxRequestEntries());
        } finally {
            System.clearProperty("lucee.coverage.maxRequestEntries");
        }
    }

    @Test
    void anExplicitRequestAndATaskDoNotBothGiveALogItsPart() throws Exception {
        Coverage.perRequestAuto(true);
        CountDownLatch read = new CountDownLatch(1);
        CountDownLatch begun = new CountDownLatch(1);
        Thread[] task = new Thread[1];
        Page parent = new Page();
        Box log = (Box) parent.getExecutionLog();
        log.onRead = () -> {
            if (Thread.currentThread() == task[0] && Thread.holdsLock(log)) { // hold the task between its read and its write, inside attach()
                read.countDown();
                try {
                    begun.await(500, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        Box child = new Box(log);
        task[0] = new Thread(() -> Requests.attach(child));
        task[0].start();
        read.await();
        Requests.begin("r", parent);
        begun.countDown();
        task[0].join();
        assertEquals("r", log.requestPart().request.id, "the explicit request is the one the log writes to");
        Requests.released(child);
        Requests.released(log);
        assertEquals(0, Requests.running(), "no part is left orphaned");
    }

    @Test
    void aBeginThatIsRefusedEndsNoRequestToMakeRoom() {
        System.setProperty("lucee.coverage.maxLiveRequests", "2");
        try {
            Requests.begin("a", new Page());
            Requests.Part a = Requests.current();
            Requests.begin("b", new Page());
            assertThrows(IllegalStateException.class, () -> Requests.begin("b", new Page()));
            assertThrows(IllegalStateException.class, () -> Requests.begin("a", new Page()));
            assertEquals(false, a.isEnded());
        } finally {
            System.clearProperty("lucee.coverage.maxLiveRequests");
        }
    }

    @Test
    void noRequestIsBegunOnAReleasedLog() {
        Page page = new Page();
        Requests.released((Box) page.getExecutionLog());
        assertThrows(IllegalStateException.class, () -> Requests.begin("r", page));
        assertEquals(0, Requests.running());
        assertEquals(false, Requests.ids().contains("r"));
    }

    @Test
    void aCallOnAReleasedLogEndsNoRequestToMakeRoom() {
        System.setProperty("lucee.coverage.maxLiveRequests", "1");
        try {
            Requests.begin("a", new Page());
            Requests.Part a = Requests.current();
            Page released = new Page();
            Requests.released((Box) released.getExecutionLog());
            assertThrows(IllegalStateException.class, () -> Requests.begin("b", released));
            assertEquals(false, a.isEnded());
        } finally {
            System.clearProperty("lucee.coverage.maxLiveRequests");
        }
    }

    /** What a part does when it folds, it does under the lock start() takes: neither runs inside the other. */
    @Test
    void startWaitsForWhoeverReadsOrFoldsTheCapture() throws Exception {
        Thread start = new Thread(Coverage::start);
        Requests.lockRead();
        try {
            start.start();
            start.join(300);
            assertEquals(true, start.isAlive());
        } finally {
            Requests.unlockRead();
        }
        start.join(5000);
        assertEquals(false, start.isAlive());
    }

    /** A race, so tried many times: it cannot fail by chance, only miss. */
    @Test
    void aReleaseThatMeetsTheEndOfItsRequestLeavesNoReportBehind() throws Exception {
        for (int round = 0; round < 3_000; round++) {
            String id = "r" + round;
            Box task = outlivingTask(id);
            CyclicBarrier both = new CyclicBarrier(2);
            Thread releasing = new Thread(() -> {
                await(both);
                Requests.release(id);
            });
            releasing.start();
            await(both);
            Requests.released(task);
            releasing.join();
            assertEquals(0, Requests.finishedKept(), "round " + round + ": a report nobody can reach is kept");
        }
    }

    private static void await(CyclicBarrier both) {
        try {
            both.await();
        } catch (InterruptedException | BrokenBarrierException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A page context as Requests sees one: what gives its execution log. */
    public static final class Page {
        final Box log = new Box(null);

        public Object getExecutionLog() {
            return log;
        }
    }

    /** A log: where its part is kept, and its parent's log. */
    static class Box implements Requests.Holder {
        private final Requests.Holder parent;
        private volatile Requests.Part part;

        Box(Requests.Holder parent) {
            this.parent = parent;
        }

        private volatile boolean released;
        /** For the tests of the races: called by each read of the part. */
        Runnable onRead;

        @Override
        public boolean isReleased() {
            return released;
        }

        @Override
        public void markReleased() {
            released = true;
        }

        @Override
        public Requests.Part requestPart() {
            Requests.Part p = part;
            if (onRead != null) {
                onRead.run();
            }
            return p;
        }

        @Override
        public void requestPart(Requests.Part p) {
            part = p;
        }

        @Override
        public Requests.Holder parentHolder() {
            return parent;
        }
    }
}
