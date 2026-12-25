package io.github.xdecock.luceecoverage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The scratch request (Requests#scratch): a probe of ours that runs inside the engine, records even when no capture is on, and leaves no trace
 * in the capture, in the requests of the user, in the counts of running requests, nor in the reads that add the running requests.
 */
class ScratchRequestTest {

    private static final String PATH = "/app/user.cfm";
    private static final String PROBE = "/app/probe.cfm";

    @BeforeEach
    @AfterEach
    void clean() {
        Requests.clearForTests();
        Recorder.active = false;
        Coverage.start();
        Coverage.stop();
    }

    private static StatementLogTest.Log log(String path) {
        return new StatementLogTest.Log(new StatementLogTest.Source(path));
    }

    private static long global(String path, int position) {
        Map<Integer, java.util.concurrent.atomic.LongAdder> m = Recorder.hitsOf(path);
        return m == null || !m.containsKey(position) ? 0 : m.get(position).sum();
    }

    /** A race, so tried many times: it cannot fail by chance, only miss. */
    @Test
    void theGateStaysOpenForAScratchOpenedWhileAnotherThreadClosesTheLast() throws Exception {
        java.util.concurrent.atomic.AtomicInteger shut = new java.util.concurrent.atomic.AtomicInteger();
        Runnable probes = () -> {
            StatementLogTest.Log probe = log(PROBE);
            for (int i = 0; i < 100_000 && shut.get() == 0; i++) {
                try (Requests.Scratch scratch = Requests.scratch(probe.pc)) {
                    if (!Recorder.scratch) {
                        shut.incrementAndGet();
                    }
                }
            }
        };
        Thread one = new Thread(probes);
        Thread two = new Thread(probes);
        one.start();
        two.start();
        one.join();
        two.join();
        assertEquals(0, shut.get(), "an open scratch request found the gate shut");
        assertFalse(Recorder.scratch, "and the last one closed it");
    }

    @Test
    void recordsWithNoCaptureAndLeavesTheRecorderAsItWas() {
        StatementLogTest.Log probe = log(PROBE);
        long entries = Recorder.state().entries();

        Requests.Scratch scratch = Requests.scratch(probe.pc);
        probe.hit(7, "a");
        probe.hit(7, "a");
        probe.hit(9, "b");
        scratch.close();

        assertEquals(2, scratch.view().byPath(PROBE).get(7), "what ran is readable after the close");
        assertEquals(1, scratch.view().byPath(PROBE).get(9));
        assertEquals(entries, Recorder.state().entries(), "no counter of the capture");
        assertEquals(0, global(PROBE, 7));
        assertFalse(Recorder.active, "recording is still off");
        assertFalse(Recorder.scratch, "and the gate is closed again");
        assertEquals(0, Requests.scratchOpen());
    }

    @Test
    void notARunningRequestNorAnOpenOneNorAKeptReport() {
        StatementLogTest.Log probe = log(PROBE);
        int kept = Requests.kept();

        Requests.Scratch scratch = Requests.scratch(probe.pc);
        probe.hit(7, "a");

        assertEquals(0, Requests.running(), "requestsRunning() is what a user of beginRequest() waits on");
        assertFalse(Requests.on, "no log looks for a request because of it");
        assertTrue(Requests.ids().isEmpty(), "no id for a user's id to meet");
        assertEquals(kept, Requests.kept());
        scratch.close();
        assertEquals(kept, Requests.kept(), "no report to evict a user's: the cap and the TTL are not touched");
        assertEquals(0, Requests.running());
    }

    @Test
    void insideACaptureNothingOfItReachesTheGlobalCountersNeitherLiveNorFolded() {
        StatementLogTest.Log user = log(PATH);
        StatementLogTest.Log probe = log(PROBE);
        Coverage.start();
        Coverage.liveGlobalRead(true);
        try {
            user.hit(1, "u");
            Requests.Scratch scratch = Requests.scratch(probe.pc);
            probe.hit(7, "a");
            user.hit(1, "u"); // another thread's log goes on recording into the capture

            assertEquals(2, global(PATH, 1));
            assertEquals(0, global(PROBE, 7), "not in the capture while it runs");
            Requests.lockRead();
            try {
                assertTrue(Requests.liveByPath(PROBE).isEmpty(), "not in a global read that adds the running requests");
            } finally {
                Requests.unlockRead();
            }
            Coverage.stop(); // stop() folds the running requests: not this one
            scratch.close();
            assertEquals(0, global(PROBE, 7), "not folded when it closes");
            assertEquals(2, global(PATH, 1));
            assertEquals(1, scratch.view().byPath(PROBE).get(7));
        } finally {
            Coverage.liveGlobalRead(false);
        }
    }

    @Test
    void whileACaptureIsStoppedOnlyTheScratchThreadRecords() {
        StatementLogTest.Log user = log(PATH);
        StatementLogTest.Log probe = log(PROBE);
        Coverage.start();
        user.hit(1, "u");
        Coverage.stop();
        long entries = Recorder.state().entries();

        Requests.Scratch scratch = Requests.scratch(probe.pc);
        probe.hit(7, "a");
        user.hit(1, "u"); // not recording: the stopped capture is frozen, though the scratch gate is open
        user.hit(2, "v");
        scratch.close();

        assertEquals(1, global(PATH, 1));
        assertEquals(0, global(PATH, 2));
        assertEquals(entries, Recorder.state().entries(), "the frozen capture is as it was");
        assertEquals(1, scratch.view().byPath(PROBE).get(7));
    }

    @Test
    void anExplicitRequestOfTheUserOnTheSameLogIsNotTouched() {
        StatementLogTest.Log log = log(PATH);
        Coverage.start();
        Coverage.beginRequest("mine", log.pc);
        log.hit(1, "u");

        Requests.Scratch scratch = Requests.scratch(log.pc);
        log.hit(5, "p");
        scratch.close();
        log.hit(1, "u");
        Coverage.endRequest("mine");

        Map<Integer, Long> mine = Requests.view("mine").byPath(PATH);
        assertEquals(2, mine.get(1));
        assertFalse(mine.containsKey(5), "the scratch's statement is not the request's");
        assertEquals(1, scratch.view().byPath(PATH).get(5));
        assertEquals(2, global(PATH, 1), "the request folds as before");
        assertEquals(0, global(PATH, 5));
        assertEquals(0, Requests.running());
    }

    @Test
    void aScratchThatIsNotClosedEndsWithTheLogWithoutUnbalancingTheCounts() {
        StatementLogTest.Log probe = log(PROBE);
        Requests.scratch(probe.pc);
        probe.hit(7, "a");

        probe.release(); // Lucee releases the log with the page context, after an abort too

        assertEquals(0, Requests.running(), "a request's end would have taken one off");
        assertEquals(0, Requests.scratchOpen());
        assertFalse(Recorder.scratch);
    }

    @Test
    void theHitsAfterTheCloseAreTheCaptures() {
        StatementLogTest.Log log = log(PATH);
        Coverage.start();
        Requests.Scratch scratch = Requests.scratch(log.pc);
        log.hit(5, "p");
        scratch.close();
        log.hit(1, "u");
        log.hit(5, "p");

        assertEquals(1, global(PATH, 1));
        assertEquals(1, global(PATH, 5));
        assertEquals(1, scratch.view().byPath(PATH).get(5), "what the scratch got stayed its own");
    }

    @Test
    void aTaskThatFirstRunsWhileItsParentHasAScratchOpenJoinsTheRequestUnderIt() throws Exception {
        StatementLogTest.Log parent = log(PATH);
        lucee.runtime.PageContext taskContext = new lucee.runtime.PageContext(parent.source, parent.pc);
        StatementLogTest.Log task = new StatementLogTest.Log(parent.source) {
            @Override
            protected Object pageContext() {
                return taskContext;
            }
        };
        Coverage.start();
        Coverage.beginRequest("mine", parent.pc);
        parent.hit(1, "u");

        Requests.Scratch scratch = Requests.scratch(parent.pc);
        Thread thread = new Thread(() -> task.hit(3, "t"));
        thread.start();
        thread.join();
        scratch.close();
        task.release();
        Coverage.endRequest("mine");

        assertEquals(1, Requests.view("mine").byPath(PATH).get(3), "the task's statement is the request's");
        assertFalse(scratch.view().byPath(PATH).containsKey(3));
        assertEquals(1, global(PATH, 3));
        assertEquals(0, Requests.running());
    }
}
