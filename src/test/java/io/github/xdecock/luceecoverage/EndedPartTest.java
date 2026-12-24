package io.github.xdecock.luceecoverage;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A log that still holds a part that has ended must not count into it: what an ended part gets is never folded. */
class EndedPartTest {

    private static final String PATH = "/app/user.cfm";

    @BeforeEach
    @AfterEach
    void clean() {
        Requests.clearForTests();
        Recorder.active = false;
        Coverage.start();
    }

    private static StatementLogTest.Log log() {
        return new StatementLogTest.Log(new StatementLogTest.Source(PATH));
    }

    private static long global(int position) {
        return Recorder.state().counter(PATH, position).sum();
    }

    @Test
    void aHitOnALogHoldingAnEndedPartIsNotLost() {
        Coverage.perRequestAuto(true);
        StatementLogTest.Log log = log();
        log.hit(5, "a");
        log.requestPart().end(); // the log is not told
        log.hit(5, "a");
        log.hit(6, "b");
        log.release();
        assertEquals(2, global(5));
        assertEquals(1, global(6));
    }

    @Test
    void anEndedPartHandedBackByAScratchCloseIsNotCountedInto() {
        StatementLogTest.Log log = log();
        Requests.begin("r", log.pc);
        log.hit(5, "a");
        Requests.Scratch scratch = Requests.scratch(log.pc);
        Requests.end("r");
        scratch.close();
        log.hit(6, "b");
        log.release();
        assertEquals(1, global(6));
    }
}
