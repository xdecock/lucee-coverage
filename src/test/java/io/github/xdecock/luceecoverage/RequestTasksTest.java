package io.github.xdecock.luceecoverage;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.concurrent.CountDownLatch;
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
        StatementLogTest.Log parent = new StatementLogTest.Log(new StatementLogTest.Source(PATH));
        Box task = new Box(parent);
        Requests.begin(id, parent.pc);
        parent.hit(5, "a");
        Requests.attach(task).cell(PATH, 7).inc();
        Requests.end(id);
        return task;
    }

    @Test
    void aRequestIsNotOverWhileATaskOfItRuns() {
        Box task = outlivingTask("r");
        assertEquals(1, Requests.running());
        assertEquals(true, Requests.view("r").live(), "a task still writes to it");
        assertEquals(true, Requests.on, "its task still needs the logs to look for requests (jumps, its own tasks)");
        Requests.released(task);
        assertEquals(false, Requests.view("r").live());
        assertEquals(false, Requests.on);
        assertEquals(1, Requests.view("r").byPath(PATH).get(7));
    }

    @Test
    void stopCountsATaskWhoseRequestWasReleasedOrItsIdUsedAgain() {
        outlivingTask("r");
        Requests.release("r");
        outlivingTask("s");
        Requests.begin("s", new StatementLogTest.Log(new StatementLogTest.Source(PATH)).pc);
        Coverage.stop();
        assertEquals(2, global(7));
    }

    @Test
    void aRequestThatOnlyWaitsForItsTasksDoesNotCountAsOpenForTheCap() {
        System.setProperty("lucee.coverage.maxLiveRequests", "2");
        try {
            outlivingTask("a");
            Requests.begin("b", new StatementLogTest.Log(new StatementLogTest.Source(PATH)).pc);
            Requests.Part b = Requests.current();
            Requests.begin("c", new StatementLogTest.Log(new StatementLogTest.Source(PATH)).pc);
            assertEquals(false, b.isEnded(), "b is one of two open requests: not ended to make room");
        } finally {
            System.clearProperty("lucee.coverage.maxLiveRequests");
        }
    }

    /** A log: where its part is kept, and its parent's log. */
    static class Box implements Requests.Holder {
        private final Requests.Holder parent;
        private volatile Requests.Part part;

        Box(Requests.Holder parent) {
            this.parent = parent;
        }

        @Override
        public Requests.Part requestPart() {
            return part;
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
